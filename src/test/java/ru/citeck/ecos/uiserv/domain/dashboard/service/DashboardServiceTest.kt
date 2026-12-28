package ru.citeck.ecos.uiserv.domain.dashboard.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.security.access.AccessDeniedException
import ru.citeck.ecos.commons.data.ObjectData
import ru.citeck.ecos.context.lib.auth.AuthContext
import ru.citeck.ecos.context.lib.auth.AuthRole
import ru.citeck.ecos.events2.type.RecordEventsService
import ru.citeck.ecos.model.lib.ModelServiceFactory
import ru.citeck.ecos.model.lib.utils.ModelUtils
import ru.citeck.ecos.model.lib.workspace.WorkspaceService
import ru.citeck.ecos.records3.RecordsService
import ru.citeck.ecos.records3.RecordsServiceFactory
import ru.citeck.ecos.records3.record.atts.dto.RecordAtts
import ru.citeck.ecos.uiserv.domain.dashdoard.api.records.DashboardRecords
import ru.citeck.ecos.uiserv.domain.dashdoard.dto.DashboardDto
import ru.citeck.ecos.uiserv.domain.dashdoard.repo.DashboardEntity
import ru.citeck.ecos.uiserv.domain.dashdoard.repo.DashboardRepository
import ru.citeck.ecos.uiserv.domain.dashdoard.service.DashboardService
import ru.citeck.ecos.webapp.api.authority.EcosAuthoritiesApi
import ru.citeck.ecos.webapp.api.entity.EntityRef
import ru.citeck.ecos.webapp.lib.spring.context.WorkspaceApiMock
import ru.citeck.ecos.webapp.lib.spring.hibernate.context.predicate.JpaSearchConverterFactory
import java.util.Locale
import java.util.Optional

class DashboardServiceTest {

    companion object {
        private const val TEAM_WS = "team-ws"
        private const val PRIVATE_WS = "private-ws"
        private const val ADMIN_WS = "admin\$ops"
        private val TEST_TYPE = ModelUtils.getTypeRef("test-type")
    }

    private lateinit var store: MutableList<DashboardEntity>
    private lateinit var repo: DashboardRepository
    private lateinit var workspacesApi: WorkspaceApiMock
    private lateinit var workspaceService: WorkspaceService
    private lateinit var recordsService: RecordsService
    private lateinit var dashboardService: DashboardService

    @BeforeEach
    fun setUp() {
        store = mutableListOf()
        repo = createInMemRepo(store)

        val recordsFactory = RecordsServiceFactory()
        recordsService = recordsFactory.recordsService

        val modelServices = ModelServiceFactory()
        workspacesApi = WorkspaceApiMock()
        modelServices.setWorkspaceApi(workspacesApi)
        workspaceService = modelServices.workspaceService

        workspacesApi.addMember(TEAM_WS, "member")
        workspacesApi.addMember(TEAM_WS, "alice")
        workspacesApi.addMember(TEAM_WS, "bob")
        workspacesApi.addMember(TEAM_WS, "manager")
        workspacesApi.addManager(TEAM_WS, "manager")
        workspacesApi.addMember(PRIVATE_WS, "secret-owner")
        workspacesApi.addManager(PRIVATE_WS, "secret-owner")

        dashboardService = DashboardService(
            repo,
            recordsService,
            mock<JpaSearchConverterFactory>(),
            workspaceService
        )

        recordsService.register(
            DashboardRecords(
                dashboardService,
                mock<RecordEventsService>(),
                mock<EcosAuthoritiesApi>(),
                workspaceService
            )
        )
    }

    @Test
    fun `ordinary user can manage own personal dashboard but not others or shared dashboards`() {
        saveAsSystem(dto("global-shared", workspace = "", authority = "", typeRef = TEST_TYPE))
        saveAsSystem(dto("global-alice", workspace = "", authority = "ALICE", typeRef = TEST_TYPE))
        saveAsSystem(dto("global-bob", workspace = "", authority = "bob", typeRef = TEST_TYPE))
        saveAsSystem(dto("global-group", workspace = "", authority = "GROUP_developers", typeRef = TEST_TYPE))

        AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            assertThat(dashboardService.canWriteDashboard(get("global-shared", ""))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("global-shared", ""))).isFalse()
            assertThat(dashboardService.canWriteDashboard(get("global-alice", ""))).isTrue()
            assertThat(dashboardService.canDeleteDashboard(get("global-alice", ""))).isTrue()
            assertThat(dashboardService.canWriteDashboard(get("global-bob", ""))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("global-bob", ""))).isFalse()
            assertThat(dashboardService.canWriteDashboard(get("global-group", ""))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("global-group", ""))).isFalse()

            assertThatThrownBy { dashboardService.removeDashboard("global-shared", "") }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { dashboardService.removeDashboard("global-shared", "default") }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { dashboardService.removeDashboard("global-bob", "") }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { dashboardService.removeDashboard("global-group", "") }
                .isInstanceOf(AccessDeniedException::class.java)

            // Alice can edit (including uppercase authority matching lowercase stored entity) without duplicating rows
            val countBefore = store.size
            val updated = dashboardService.saveDashboard(
                get("global-alice", "").copy()
                    .withAuthority("ALICE")
                    .withConfig(ObjectData.create("""{"updated":true}"""))
                    .build()
            )
            assertThat(updated.id).isEqualTo("global-alice")
            assertThat(updated.authority).isEqualTo("alice")
            assertThat(updated.config["updated"].asBoolean()).isTrue()
            assertThat(store).hasSize(countBefore)

            // Same mixed-case authority lookup works for appliedToRef personal dashboards
            val recordRef = EntityRef.valueOf("workspace://SpaceStore/alice-rec-1")
            val appliedCreated = dashboardService.saveDashboard(
                dto("global-alice-applied", workspace = "", authority = "alice", appliedToRef = recordRef)
            )
            val countAfterAppliedCreate = store.size
            val appliedUpdated = dashboardService.saveDashboard(
                appliedCreated.copy()
                    .withAuthority("ALICE")
                    .withConfig(ObjectData.create("""{"appliedUpdated":true}"""))
                    .build()
            )
            assertThat(appliedUpdated.id).isEqualTo(appliedCreated.id)
            assertThat(appliedUpdated.config["appliedUpdated"].asBoolean()).isTrue()
            assertThat(store).hasSize(countAfterAppliedCreate)

            dashboardService.removeDashboard("global-alice", "default")
            assertThat(dashboardService.getDashboardById("global-alice", "")).isEmpty()
            assertThat(dashboardService.getDashboardById("global-shared", "")).isPresent
            assertThat(dashboardService.getDashboardById("global-bob", "")).isPresent
            assertThat(dashboardService.getDashboardById("global-group", "")).isPresent
        }
    }

    @Test
    fun `workspace permissions distinguish member manager outsider and personal workspaces`() {
        saveAsSystem(dto("team-shared", workspace = TEAM_WS, authority = "", typeRef = TEST_TYPE))
        saveAsSystem(dto("team-alice", workspace = TEAM_WS, authority = "alice", typeRef = TEST_TYPE))
        saveAsSystem(dto("team-group", workspace = TEAM_WS, authority = "GROUP_team", typeRef = TEST_TYPE))
        saveAsSystem(dto("alice-ws-shared", workspace = "user\$alice", authority = "", typeRef = TEST_TYPE))
        saveAsSystem(dto("alice-ws-personal", workspace = "user\$alice", authority = "alice", typeRef = TEST_TYPE))
        saveAsSystem(dto("admin-ws-shared", workspace = ADMIN_WS, authority = "", typeRef = TEST_TYPE))
        saveAsSystem(dto("admin-ws-alice", workspace = ADMIN_WS, authority = "alice", typeRef = TEST_TYPE))

        // Member in team-ws: can manage own personal dashboard, cannot manage shared or group dashboard
        AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            assertThat(dashboardService.canWriteDashboard(get("team-shared", TEAM_WS))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("team-shared", TEAM_WS))).isFalse()
            assertThat(dashboardService.canWriteDashboard(get("team-alice", TEAM_WS))).isTrue()
            assertThat(dashboardService.canDeleteDashboard(get("team-alice", TEAM_WS))).isTrue()
            assertThat(dashboardService.canWriteDashboard(get("team-group", TEAM_WS))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("team-group", TEAM_WS))).isFalse()

            // Own personal workspace user$alice: both shared and personal dashboards allowed
            assertThat(dashboardService.canWriteDashboard(get("alice-ws-shared", "user\$alice"))).isTrue()
            assertThat(dashboardService.canDeleteDashboard(get("alice-ws-shared", "user\$alice"))).isTrue()
            assertThat(dashboardService.canWriteDashboard(get("alice-ws-personal", "user\$alice"))).isTrue()
            assertThat(dashboardService.canDeleteDashboard(get("alice-ws-personal", "user\$alice"))).isTrue()

            // admin$* workspace denied for ordinary user even when authority == alice
            assertThat(dashboardService.canWriteDashboard(get("admin-ws-shared", ADMIN_WS))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("admin-ws-shared", ADMIN_WS))).isFalse()
            assertThat(dashboardService.canWriteDashboard(get("admin-ws-alice", ADMIN_WS))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("admin-ws-alice", ADMIN_WS))).isFalse()
            assertThatThrownBy { dashboardService.removeDashboard("admin-ws-alice", ADMIN_WS) }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy {
                dashboardService.saveDashboard(dto("new-in-admin", workspace = ADMIN_WS, authority = "alice"))
            }.isInstanceOf(AccessDeniedException::class.java)

            dashboardService.removeDashboard("team-alice", TEAM_WS)
            assertThat(dashboardService.getDashboardById("team-alice", TEAM_WS)).isEmpty()
            dashboardService.removeDashboard("alice-ws-shared", "user\$alice")
            assertThat(dashboardService.getDashboardById("alice-ws-shared", "user\$alice")).isEmpty()
        }

        // Bob cannot manage anything in user$alice
        AuthContext.runAs("bob", listOf(AuthRole.USER)) {
            assertThat(dashboardService.canWriteDashboard(get("alice-ws-personal", "user\$alice"))).isFalse()
            assertThatThrownBy { dashboardService.removeDashboard("alice-ws-personal", "user\$alice") }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy {
                dashboardService.saveDashboard(dto("bob-in-alice-ws", workspace = "user\$alice", authority = "bob"))
            }.isInstanceOf(AccessDeniedException::class.java)
        }

        // Manager in team-ws: can manage shared workspace dashboard, CANNOT manage another user's personal or group dashboard
        saveAsSystem(dto("team-bob", workspace = TEAM_WS, authority = "bob", typeRef = TEST_TYPE))
        AuthContext.runAs("manager", listOf(AuthRole.USER)) {
            assertThat(dashboardService.canWriteDashboard(get("team-shared", TEAM_WS))).isTrue()
            assertThat(dashboardService.canDeleteDashboard(get("team-shared", TEAM_WS))).isTrue()
            assertThat(dashboardService.canWriteDashboard(get("team-bob", TEAM_WS))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("team-bob", TEAM_WS))).isFalse()
            assertThat(dashboardService.canWriteDashboard(get("team-group", TEAM_WS))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("team-group", TEAM_WS))).isFalse()

            assertThatThrownBy { dashboardService.removeDashboard("team-bob", TEAM_WS) }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { dashboardService.removeDashboard("team-group", TEAM_WS) }
                .isInstanceOf(AccessDeniedException::class.java)

            // Manager creates a shared dashboard (blank authority stays blank in managed workspace)
            val createdShared = dashboardService.saveDashboard(
                dto("team-new-shared", workspace = TEAM_WS, authority = "", typeRef = ModelUtils.getTypeRef("other"))
            )
            assertThat(createdShared.authority).isEmpty()

            // Manager can delete shared dashboard in managed workspace
            dashboardService.removeDashboard("team-shared", TEAM_WS)
            assertThat(dashboardService.getDashboardById("team-shared", TEAM_WS)).isEmpty()
        }

        // Non-member outsider cannot even save personal dashboard into private-ws
        AuthContext.runAs("outsider", listOf(AuthRole.USER)) {
            assertThatThrownBy {
                dashboardService.saveDashboard(dto("outsider-private", workspace = PRIVATE_WS, authority = "outsider"))
            }.isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy {
                dashboardService.removeDashboard("non-existent", PRIVATE_WS)
            }.isInstanceOf(AccessDeniedException::class.java)
        }
    }

    @Test
    fun `custom dashboard without typeRef or appliedToRef cannot be overwritten by ordinary user`() {
        saveAsSystem(dto("custom-global-shared", workspace = "", authority = ""))
        saveAsSystem(dto("custom-bob", workspace = "", authority = "bob"))
        saveAsSystem(dto("custom-team-shared", workspace = TEAM_WS, authority = ""))

        AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            // Attempting to overwrite shared custom dashboard via saveDashboard (authority blank -> rewritten to alice,
            // findEntityForDto resolves by extId+workspace to the shared entity -> MUST be denied)
            assertThatThrownBy {
                dashboardService.saveDashboard(
                    dto("custom-global-shared", workspace = "", authority = "")
                        .copy().withConfig(ObjectData.create("""{"pwned":true}""")).build()
                )
            }.isInstanceOf(AccessDeniedException::class.java)

            // Attempting with workspace = "default" (normalized before updateAuthority)
            assertThatThrownBy {
                dashboardService.saveDashboard(
                    dto("custom-global-shared", workspace = "default", authority = "alice")
                        .copy().withConfig(ObjectData.create("""{"pwned":true}""")).build()
                )
            }.isInstanceOf(AccessDeniedException::class.java)

            // Attempting via saveDashboardIfNotUserModified
            assertThatThrownBy {
                dashboardService.saveDashboardIfNotUserModified(
                    dto("custom-global-shared", workspace = "", authority = "alice")
                )
            }.isInstanceOf(AccessDeniedException::class.java)

            // Attempting to overwrite Bob's custom dashboard by spoofing authority = alice
            assertThatThrownBy {
                dashboardService.saveDashboard(
                    dto("custom-bob", workspace = "", authority = "alice")
                        .copy().withConfig(ObjectData.create("""{"pwned":true}""")).build()
                )
            }.isInstanceOf(AccessDeniedException::class.java)

            // Attempting to overwrite shared workspace custom dashboard as non-manager member
            assertThatThrownBy {
                dashboardService.saveDashboard(
                    dto("custom-team-shared", workspace = TEAM_WS, authority = "alice")
                )
            }.isInstanceOf(AccessDeniedException::class.java)

            // Attempting via DashboardRecords.mutate with blank recordId and matching id in payload
            assertThatThrownBy {
                recordsService.mutate(
                    RecordAtts(
                        EntityRef.valueOf("dashboard@"),
                        ObjectData.create(mapOf("id" to "custom-global-shared", "config" to mapOf("pwned" to true)))
                    )
                )
            }.isInstanceOf(AccessDeniedException::class.java)
        }
    }

    @Test
    fun `mutate by explicit record id enforces write access and avoids workspace oracle`() {
        saveAsSystem(dto("global-typed", workspace = "", authority = "", typeRef = TEST_TYPE))
        saveAsSystem(dto("private-typed", workspace = PRIVATE_WS, authority = "", typeRef = TEST_TYPE))

        AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            // Direct mutation by record ID of global shared dashboard fails even when trying to clear typeRef or spoof authority
            assertThatThrownBy {
                recordsService.mutate(
                    EntityRef.valueOf("dashboard@global-typed"),
                    mapOf("authority" to "alice", "typeRef" to "", "config" to mapOf("pwned" to true))
                )
            }.isInstanceOf(AccessDeniedException::class.java)

            // Non-existent dashboard in unauthorized workspace fails with AccessDeniedException (no existence oracle)
            assertThatThrownBy {
                recordsService.mutate(
                    EntityRef.valueOf("dashboard@$PRIVATE_WS:does-not-exist"),
                    mapOf("config" to mapOf("x" to 1))
                )
            }.isInstanceOf(AccessDeniedException::class.java)

            // Existing dashboard in unauthorized workspace also fails with AccessDeniedException
            assertThatThrownBy {
                recordsService.mutate(
                    EntityRef.valueOf("dashboard@$PRIVATE_WS:private-typed"),
                    mapOf("config" to mapOf("x" to 1))
                )
            }.isInstanceOf(AccessDeniedException::class.java)

            // Legitimate personal dashboard creation from shared typed dashboard via empty record id ("dashboard@")
            val personalRef = recordsService.mutate(
                RecordAtts(
                    EntityRef.valueOf("dashboard@"),
                    ObjectData.create(
                        mapOf(
                            "id" to "global-typed",
                            "typeRef" to TEST_TYPE.toString(),
                            "config" to mapOf("personal" to true)
                        )
                    )
                )
            )
            assertThat(personalRef.getLocalId()).isNotEqualTo("global-typed")
            val personal = dashboardService.getDashboardById(personalRef.getLocalId(), "").orElseThrow()
            assertThat(personal.authority).isEqualTo("alice")
            assertThat(personal.config["personal"].asBoolean()).isTrue()

            // Original shared dashboard untouched
            val shared = dashboardService.getDashboardById("global-typed", "").orElseThrow()
            assertThat(shared.authority).isEmpty()
            assertThat(shared.config["personal"].asBoolean()).isFalse()

            // Alice can inspect permissions and delete her own personal dashboard
            assertThat(recordsService.getAtt(personalRef, "permissions._has.Read?bool").asBoolean()).isTrue()
            assertThat(recordsService.getAtt(personalRef, "permissions._has.Write?bool").asBoolean()).isTrue()
            assertThat(recordsService.getAtt(personalRef, "permissions._has.Delete?bool").asBoolean()).isTrue()
            assertThat(recordsService.getAtt(personalRef, "permissions._has.Unknown?bool").asBoolean()).isFalse()

            val sharedRef = EntityRef.valueOf("dashboard@global-typed")
            assertThat(recordsService.getAtt(sharedRef, "permissions._has.Read?bool").asBoolean()).isTrue()
            assertThat(recordsService.getAtt(sharedRef, "permissions._has.Write?bool").asBoolean()).isFalse()
            assertThat(recordsService.getAtt(sharedRef, "permissions._has.Delete?bool").asBoolean()).isFalse()

            recordsService.delete(personalRef)
            assertThat(dashboardService.getDashboardById(personalRef.getLocalId(), "")).isEmpty()
        }
    }

    @Test
    fun `restrictAccessToEditDashboard blocks all non-admins while allowing admin and system`() {
        saveAsSystem(dto("alice-personal", workspace = "", authority = "alice", typeRef = TEST_TYPE))
        saveAsSystem(dto("team-shared", workspace = TEAM_WS, authority = "", typeRef = TEST_TYPE))
        dashboardService.restrictAccessToEditDashboard = true

        AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            assertThat(dashboardService.canWriteDashboard(get("alice-personal", ""))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("alice-personal", ""))).isFalse()
            assertThatThrownBy {
                dashboardService.saveDashboard(get("alice-personal", ""))
            }.isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy {
                dashboardService.removeDashboard("alice-personal", "")
            }.isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy {
                dashboardService.removeDashboard("non-existent", "")
            }.isInstanceOf(AccessDeniedException::class.java)
        }

        AuthContext.runAs("manager", listOf(AuthRole.USER)) {
            assertThat(dashboardService.canWriteDashboard(get("team-shared", TEAM_WS))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("team-shared", TEAM_WS))).isFalse()
            assertThatThrownBy {
                dashboardService.saveDashboard(get("team-shared", TEAM_WS))
            }.isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy {
                dashboardService.removeDashboard("team-shared", TEAM_WS)
            }.isInstanceOf(AccessDeniedException::class.java)
        }

        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            assertThat(dashboardService.canWriteDashboard(get("alice-personal", ""))).isTrue()
            assertThat(dashboardService.canDeleteDashboard(get("alice-personal", ""))).isTrue()
            dashboardService.saveDashboard(get("alice-personal", ""))
            dashboardService.removeDashboard("alice-personal", "")
            assertThat(dashboardService.getDashboardById("alice-personal", "")).isEmpty()
        }

        AuthContext.runAsSystem {
            assertThat(dashboardService.canWriteDashboard(get("team-shared", TEAM_WS))).isTrue()
            assertThat(dashboardService.canDeleteDashboard(get("team-shared", TEAM_WS))).isTrue()
            dashboardService.removeDashboard("team-shared", TEAM_WS)
            assertThat(dashboardService.getDashboardById("team-shared", TEAM_WS)).isEmpty()
        }
    }

    @Test
    fun `default dashboards keep edit and delete protection across roles`() {
        saveAsSystem(dto("user-dashboard", workspace = "", authority = "", typeRef = TEST_TYPE))

        AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            assertThat(dashboardService.canWriteDashboard(get("user-dashboard", ""))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("user-dashboard", ""))).isFalse()
            assertThatThrownBy { dashboardService.removeDashboard("user-dashboard", "") }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("You can't delete default dashboard")
        }

        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            assertThat(dashboardService.canWriteDashboard(get("user-dashboard", ""))).isTrue()
            assertThat(dashboardService.canDeleteDashboard(get("user-dashboard", ""))).isFalse()
            assertThatThrownBy { dashboardService.removeDashboard("user-dashboard", "") }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("You can't delete default dashboard")
            dashboardService.saveDashboard(
                get("user-dashboard", "").copy().withConfig(ObjectData.create("""{"admin":true}""")).build()
            )
        }

        AuthContext.runAsSystem {
            assertThat(dashboardService.canWriteDashboard(get("user-dashboard", ""))).isTrue()
            assertThat(dashboardService.canDeleteDashboard(get("user-dashboard", ""))).isTrue()
            dashboardService.removeDashboard("user-dashboard", "")
            assertThat(dashboardService.getDashboardById("user-dashboard", "")).isEmpty()
        }
    }

    @Test
    fun `blank dashboard id and blank run-as user have no permissions and throw AccessDeniedException`() {
        val blankDto = DashboardDto.create().build()
        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            assertThat(dashboardService.canWriteDashboard(blankDto)).isFalse()
            assertThat(dashboardService.canDeleteDashboard(blankDto)).isFalse()
        }

        saveAsSystem(dto("global-alice", workspace = "", authority = "alice", typeRef = TEST_TYPE))
        AuthContext.runAs("", emptyList()) {
            assertThat(dashboardService.canWriteDashboard(get("global-alice", ""))).isFalse()
            assertThat(dashboardService.canDeleteDashboard(get("global-alice", ""))).isFalse()
            assertThatThrownBy {
                dashboardService.saveDashboard(dto("anon-dash", workspace = "", authority = ""))
            }.isInstanceOf(AccessDeniedException::class.java)
                .hasMessage("User is not authenticated")
            assertThatThrownBy {
                dashboardService.removeDashboard("global-alice", "")
            }.isInstanceOf(AccessDeniedException::class.java)
                .hasMessage("User is not authenticated")
            assertThatThrownBy {
                dashboardService.removeDashboard("non-existent", "")
            }.isInstanceOf(AccessDeniedException::class.java)
                .hasMessage("User is not authenticated")
        }
    }

    @Test
    fun `removeDashboard produces uniform AccessDeniedException for existing and missing targets`() {
        saveAsSystem(dto("private-existing", workspace = PRIVATE_WS, authority = "", typeRef = TEST_TYPE))
        saveAsSystem(dto("alice-existing", workspace = "", authority = "alice", typeRef = TEST_TYPE))

        AuthContext.runAs("outsider", listOf(AuthRole.USER)) {
            val existingEx = catchAccessDenied { dashboardService.removeDashboard("private-existing", PRIVATE_WS) }
            assertThat(existingEx.message).isEqualTo(
                "Permission denied. You can't delete dashboard 'private-existing' in workspace '$PRIVATE_WS'"
            )
        }
        AuthContext.runAsSystem {
            dashboardService.removeDashboard("private-existing", PRIVATE_WS)
        }
        AuthContext.runAs("outsider", listOf(AuthRole.USER)) {
            val missingSameIdEx = catchAccessDenied { dashboardService.removeDashboard("private-existing", PRIVATE_WS) }
            assertThat(missingSameIdEx.message).isEqualTo(
                "Permission denied. You can't delete dashboard 'private-existing' in workspace '$PRIVATE_WS'"
            )
        }

        dashboardService.restrictAccessToEditDashboard = true
        AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            val existingEx = catchAccessDenied { dashboardService.removeDashboard("alice-existing", "") }
            val missingEx = catchAccessDenied { dashboardService.removeDashboard("alice-missing", "") }
            assertThat(existingEx.message).isEqualTo(missingEx.message)
            assertThat(existingEx.message)
                .isEqualTo("Permission denied. Dashboard editing is restricted to administrators")
        }
    }

    @Test
    fun `mapToEntity does not overwrite concurrently created custom dashboard when entityBefore is null`() {
        val concurrentId = "race-custom-id"
        var lookupCount = 0
        whenever(repo.findByExtIdAndWorkspace(concurrentId, "")).thenAnswer {
            lookupCount++
            if (lookupCount == 1) {
                // First lookup in saveDashboard -> findEntityForDto sees no row yet,
                // then a concurrent admin/shared custom dashboard is inserted before mapToEntity runs.
                val concurrent = DashboardEntity().apply {
                    extId = concurrentId
                    workspace = ""
                    authority = null
                    typeRef = ""
                    scope = ""
                    config = """{"concurrent":"shared-original"}""".toByteArray()
                }
                store.add(concurrent)
                Optional.empty()
            } else {
                Optional.ofNullable(store.firstOrNull { it.extId == concurrentId && (it.workspace ?: "") == "" })
            }
        }

        val saved = AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            dashboardService.saveDashboard(
                dto(concurrentId, workspace = "", authority = "alice")
                    .copy()
                    .withConfig(ObjectData.create("""{"alice":"attempt"}"""))
                    .build()
            )
        }

        // Saved dashboard must get a distinct generated UUID and NOT overwrite the concurrent shared row
        assertThat(saved.id).isNotEqualTo(concurrentId)
        assertThat(saved.authority).isEqualTo("alice")

        val concurrentRow = store.single { it.extId == concurrentId && (it.workspace ?: "") == "" }
        assertThat(concurrentRow.authority).isNull()
        assertThat(String(concurrentRow.config)).contains("shared-original").doesNotContain("attempt")
    }

    private fun catchAccessDenied(block: () -> Unit): AccessDeniedException {
        try {
            block()
        } catch (ex: AccessDeniedException) {
            return ex
        }
        throw AssertionError("Expected AccessDeniedException to be thrown")
    }

    private fun saveAsSystem(dto: DashboardDto): DashboardDto {
        return AuthContext.runAsSystem { dashboardService.saveDashboard(dto) }
    }

    private fun get(id: String, workspace: String): DashboardDto {
        return dashboardService.getDashboardById(id, workspace).orElseThrow()
    }

    private fun dto(
        id: String,
        workspace: String = "",
        authority: String = "",
        typeRef: EntityRef = EntityRef.EMPTY,
        appliedToRef: EntityRef = EntityRef.EMPTY
    ): DashboardDto {
        return DashboardDto.create()
            .withId(id)
            .withWorkspace(workspace)
            .withAuthority(authority)
            .withTypeRef(typeRef)
            .withAppliedToRef(appliedToRef)
            .withConfig(ObjectData.create("""{"id":"$id"}"""))
            .build()
    }

    private fun createInMemRepo(entities: MutableList<DashboardEntity>): DashboardRepository {
        val mockRepo = Mockito.mock(DashboardRepository::class.java)

        whenever(mockRepo.save(any<DashboardEntity>())).thenAnswer { inv ->
            val entity = inv.getArgument<DashboardEntity>(0)
            if (entity.authority != null) {
                entity.authority = entity.authority.lowercase(Locale.ENGLISH)
            }
            entities.removeIf { it === entity || (it.extId == entity.extId && (it.workspace ?: "") == (entity.workspace ?: "")) }
            entities.add(entity)
            entity
        }
        whenever(mockRepo.delete(any<DashboardEntity>())).thenAnswer { inv ->
            val entity = inv.getArgument<DashboardEntity>(0)
            entities.removeIf { it === entity || (it.extId == entity.extId && (it.workspace ?: "") == (entity.workspace ?: "")) }
            Unit
        }
        whenever(mockRepo.findByExtIdAndWorkspace(any(), any())).thenAnswer { inv ->
            val extId = inv.getArgument<String>(0)
            val ws = inv.getArgument<String>(1)
            Optional.ofNullable(entities.firstOrNull { it.extId == extId && (it.workspace ?: "") == ws })
        }
        whenever(mockRepo.findByTypeRefForAll(any(), any(), any())).thenAnswer { inv ->
            val typeRef = inv.getArgument<String>(0)
            val scope = inv.getArgument<String>(1)
            val ws = inv.getArgument<String>(2)
            Optional.ofNullable(
                entities.firstOrNull {
                    it.typeRef == typeRef && it.authority == null && it.scope == scope && (it.workspace ?: "") == ws
                }
            )
        }
        whenever(mockRepo.findByRecordRefForAll(any(), any(), any())).thenAnswer { inv ->
            val ref = inv.getArgument<String>(0)
            val scope = inv.getArgument<String>(1)
            val ws = inv.getArgument<String>(2)
            Optional.ofNullable(
                entities.firstOrNull {
                    it.appliedToRef == ref && it.authority == null && it.scope == scope && (it.workspace ?: "") == ws
                }
            )
        }
        whenever(mockRepo.findByAuthorityAndTypeRefAndScopeAndWorkspace(anyOrNull(), any(), any(), any())).thenAnswer { inv ->
            val auth = inv.getArgument<String?>(0)
            val typeRef = inv.getArgument<String>(1)
            val scope = inv.getArgument<String>(2)
            val ws = inv.getArgument<String>(3)
            Optional.ofNullable(
                entities.firstOrNull {
                    it.authority == auth &&
                        it.typeRef == typeRef &&
                        it.scope == scope &&
                        (it.workspace ?: "") == ws
                }
            )
        }
        whenever(mockRepo.findByAuthorityAndAppliedToRefAndScopeAndWorkspace(anyOrNull(), any(), any(), any())).thenAnswer { inv ->
            val auth = inv.getArgument<String?>(0)
            val ref = inv.getArgument<String>(1)
            val scope = inv.getArgument<String>(2)
            val ws = inv.getArgument<String>(3)
            Optional.ofNullable(
                entities.firstOrNull {
                    it.authority == auth &&
                        it.appliedToRef == ref &&
                        it.scope == scope &&
                        (it.workspace ?: "") == ws
                }
            )
        }
        whenever(mockRepo.findAll()).thenAnswer { entities.toList() }

        return mockRepo
    }
}

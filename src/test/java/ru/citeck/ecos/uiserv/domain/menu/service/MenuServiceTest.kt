package ru.citeck.ecos.uiserv.domain.menu.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.security.access.AccessDeniedException
import ru.citeck.ecos.context.lib.auth.AuthContext
import ru.citeck.ecos.context.lib.auth.AuthRole
import ru.citeck.ecos.model.lib.ModelServiceFactory
import ru.citeck.ecos.model.lib.workspace.IdInWs
import ru.citeck.ecos.model.lib.workspace.api.WorkspaceApi
import ru.citeck.ecos.model.lib.workspace.api.WsMembershipType
import ru.citeck.ecos.records3.RecordsServiceFactory
import ru.citeck.ecos.records3.record.dao.delete.DelStatus
import ru.citeck.ecos.uiserv.domain.i18n.service.MessageResolver
import ru.citeck.ecos.uiserv.domain.menu.api.records.MenuRecords
import ru.citeck.ecos.uiserv.domain.menu.dto.MenuDto
import ru.citeck.ecos.uiserv.domain.menu.service.format.MenuReaderService
import ru.citeck.ecos.uiserv.domain.menu.service.format.json.JsonMenuReader
import ru.citeck.ecos.uiserv.domain.menu.service.testutils.MenuInMemDao
import ru.citeck.ecos.uiserv.domain.menu.service.testutils.MenuTestBase
import ru.citeck.ecos.webapp.api.authority.EcosAuthoritiesApi
import ru.citeck.ecos.webapp.api.entity.EntityRef

class MenuServiceTest : MenuTestBase() {

    companion object {
        private const val TEAM_WS = "team-ws"
        private const val ADMIN_WS = "admin\$ops"
    }

    @BeforeEach
    fun setUpWorkspaces() {
        workspacesApi.addMember(TEAM_WS, "member")
        workspacesApi.addMember(TEAM_WS, "manager")
        workspacesApi.addManager(TEAM_WS, "manager")
    }

    @Test
    fun `canWriteToWorkspace enforces admin for global and admin workspaces and manager or owner for others`() {
        val globalVariants = listOf(null, "", " ", "default", ADMIN_WS)

        AuthContext.runAs("outsider", listOf(AuthRole.USER)) {
            for (ws in globalVariants + listOf(TEAM_WS, "user\$alice")) {
                assertThat(menuService.canWriteToWorkspace(ws))
                    .describedAs("outsider on workspace '$ws'")
                    .isFalse()
            }
            assertThat(menuService.canWriteToWorkspace("user\$outsider")).isTrue()
        }

        AuthContext.runAs("member", listOf(AuthRole.USER)) {
            assertThat(menuService.canWriteToWorkspace(TEAM_WS)).isFalse()
            assertThat(menuService.canWriteToWorkspace("user\$member")).isTrue()
            assertThat(menuService.canWriteToWorkspace("user\$alice")).isFalse()
        }

        AuthContext.runAs("manager", listOf(AuthRole.USER)) {
            assertThat(menuService.canWriteToWorkspace(TEAM_WS)).isTrue()
            for (ws in globalVariants + listOf("user\$alice")) {
                assertThat(menuService.canWriteToWorkspace(ws))
                    .describedAs("manager on workspace '$ws'")
                    .isFalse()
            }
        }

        AuthContext.runAs("", emptyList()) {
            for (ws in globalVariants + listOf(TEAM_WS, "user\$alice")) {
                assertThat(menuService.canWriteToWorkspace(ws))
                    .describedAs("anonymous on workspace '$ws'")
                    .isFalse()
            }
        }

        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            for (ws in globalVariants + listOf(TEAM_WS, "user\$alice")) {
                assertThat(menuService.canWriteToWorkspace(ws))
                    .describedAs("admin on workspace '$ws'")
                    .isTrue()
            }
        }

        AuthContext.runAsSystem {
            for (ws in globalVariants + listOf(TEAM_WS, "user\$alice")) {
                assertThat(menuService.canWriteToWorkspace(ws))
                    .describedAs("system on workspace '$ws'")
                    .isTrue()
            }
        }
    }

    @Test
    fun `save and delete enforce workspace and admin permissions`() {
        AuthContext.runAsSystem {
            deployMenuArtifacts()
            menuService.save(menu("global-menu", ""))
            menuService.save(menu("team-menu", TEAM_WS))
            menuService.save(menu("admin-ws-menu", ADMIN_WS))
            menuService.save(menu("alice-personal-menu", "user\$alice"))
        }

        // Ordinary outsider cannot create, change, or delete global/admin/team/other-user menus
        AuthContext.runAs("outsider", listOf(AuthRole.USER)) {
            for (ws in listOf("", "default", " ", ADMIN_WS, TEAM_WS, "user\$alice")) {
                assertThatThrownBy { menuService.save(menu("new-$ws", ws)) }
                    .isInstanceOf(AccessDeniedException::class.java)
                    .hasMessageContaining("can't create menu")
            }
            assertThatThrownBy { menuService.save(menu("global-menu", "")) }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't change menu")

            assertThatThrownBy { menuService.delete(IdInWs.create("", "global-menu")) }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")
            assertThatThrownBy { menuService.delete(IdInWs.create("default", "global-menu")) }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")
            assertThatThrownBy { menuService.delete(IdInWs.create(TEAM_WS, "team-menu")) }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")
            assertThatThrownBy { menuService.delete(IdInWs.create(ADMIN_WS, "admin-ws-menu")) }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")
            assertThatThrownBy { menuService.delete(IdInWs.create("user\$alice", "alice-personal-menu")) }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")

            // Unauthorized delete on a default menu throws AccessDeniedException BEFORE isDefaultMenu
            assertThatThrownBy { menuService.delete(IdInWs.create("", "default-menu")) }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")
            assertThatThrownBy { menuRecords.delete("default-menu") }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")
        }

        // Member (non-manager) in team-ws cannot mutate or delete team-menu
        AuthContext.runAs("member", listOf(AuthRole.USER)) {
            assertThatThrownBy { menuService.save(menu("team-menu", TEAM_WS)) }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't change menu")
            assertThatThrownBy { menuService.delete(IdInWs.create(TEAM_WS, "team-menu")) }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")
        }

        // Alice can create, update, and delete menu in her own personal workspace user$alice
        AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            menuService.save(menu("alice-new", "user\$alice"))
            assertThat(menuService.getMenu(IdInWs.create("user\$alice", "alice-new"))).isPresent
            menuService.delete(IdInWs.create("user\$alice", "alice-new"))
            assertThat(menuService.getMenu(IdInWs.create("user\$alice", "alice-new"))).isEmpty()
        }

        // Manager can create, update, and delete menu in team-ws, and default menus stay protected
        AuthContext.runAs("manager", listOf(AuthRole.USER)) {
            menuService.save(menu("team-new", TEAM_WS))
            assertThat(menuService.getMenu(IdInWs.create(TEAM_WS, "team-new"))).isPresent
            assertThat(menuRecords.delete(workspaceService.addWsPrefixToId("team-new", TEAM_WS)))
                .isEqualTo(DelStatus.OK)
            assertThat(menuService.getMenu(IdInWs.create(TEAM_WS, "team-new"))).isEmpty()
            assertThat(menuRecords.delete(workspaceService.addWsPrefixToId("default-ws-menu", TEAM_WS)))
                .isEqualTo(DelStatus.PROTECTED)
        }

        // Admin and SYSTEM can delete non-default menus anywhere, while default menus return PROTECTED and remain
        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            assertThat(menuRecords.delete("default-menu-v1")).isEqualTo(DelStatus.PROTECTED)
            assertThat(menuService.getMenu(IdInWs.create("", "default-menu-v1"))).isPresent

            assertThat(menuRecords.delete("global-menu")).isEqualTo(DelStatus.OK)
            assertThat(menuService.getMenu(IdInWs.create("", "global-menu"))).isEmpty()
        }

        AuthContext.runAsSystem {
            assertThat(menuRecords.delete("default-ws-menu")).isEqualTo(DelStatus.PROTECTED)
            assertThat(menuService.getMenu(IdInWs.create("", "default-ws-menu"))).isPresent
            menuService.delete(IdInWs.create(ADMIN_WS, "admin-ws-menu"))
            assertThat(menuService.getMenu(IdInWs.create(ADMIN_WS, "admin-ws-menu"))).isEmpty()
        }
    }

    @Test
    fun `menu permissions expose case-insensitive read write delete and reject unknown permissions`() {
        AuthContext.runAsSystem {
            deployMenuArtifacts()
            menuService.save(menu("global-menu", ""))
            menuService.save(menu("team-menu", TEAM_WS))
        }

        val globalRef = EntityRef.create("menu", "global-menu")
        val defaultRef = EntityRef.create("menu", "default-menu-v1")
        val teamRef = EntityRef.create("menu", workspaceService.addWsPrefixToId("team-menu", TEAM_WS))

        AuthContext.runAs("outsider", listOf(AuthRole.USER)) {
            assertPerms(globalRef, read = true, write = false, delete = false)
            assertPerms(defaultRef, read = true, write = false, delete = false)
            assertPerms(teamRef, read = false, write = false, delete = false)
        }

        AuthContext.runAs("member", listOf(AuthRole.USER)) {
            assertPerms(teamRef, read = true, write = false, delete = false)
        }

        AuthContext.runAs("manager", listOf(AuthRole.USER)) {
            assertPerms(teamRef, read = true, write = true, delete = true)
            assertPerms(globalRef, read = true, write = false, delete = false)
        }

        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            assertPerms(globalRef, read = true, write = true, delete = true)
            assertPerms(defaultRef, read = true, write = false, delete = false)
            assertPerms(teamRef, read = true, write = true, delete = true)
        }
    }

    @Test
    fun `menu records enforce permissions for personal and admin system-id workspaces`() {
        // Production WorkspaceApi maps user$<login> <-> user__<login> and admin$<id> <-> admin__<id>
        // so wsSysId never contains '$', allowing convertToIdInWs to parse wsSysId:localId.
        val modelServices = ModelServiceFactory()
        modelServices.setWorkspaceApi(object : WorkspaceApi {
            override fun getNestedWorkspaces(workspaces: Collection<String>): List<Set<String>> = workspaces.map { emptySet() }

            override fun getUserWorkspaces(user: String, membershipType: WsMembershipType): Set<String> = setOf("user\$$user")

            override fun isUserManagerOf(user: String, workspace: String): Boolean = false

            override fun mapIdentifiers(
                identifiers: List<String>,
                mappingType: WorkspaceApi.IdMappingType
            ): List<String> = when (mappingType) {
                WorkspaceApi.IdMappingType.WS_ID_TO_SYS_ID -> identifiers.map { it.replace("$", "__") }
                WorkspaceApi.IdMappingType.WS_SYS_ID_TO_ID -> identifiers.map {
                    if (it.startsWith("user__")) {
                        "user\$" + it.removePrefix("user__")
                    } else if (it.startsWith("admin__")) {
                        "admin\$" + it.removePrefix("admin__")
                    } else {
                        it
                    }
                }
                WorkspaceApi.IdMappingType.NO_MAPPING -> identifiers
            }
        })
        val mappedWsService = modelServices.workspaceService
        val mappedRecords = RecordsServiceFactory().recordsService
        val reader = MenuReaderService().apply { setReaders(listOf(JsonMenuReader())) }
        val mappedMenuService = MenuService(MenuInMemDao(), reader, mappedWsService, mappedRecords)
        val mappedMenuRecords = MenuRecords(
            mappedMenuService,
            object : MessageResolver {
                override fun getMessage(key: String): String = key
            },
            Mockito.mock(EcosAuthoritiesApi::class.java),
            mappedWsService
        )
        mappedRecords.register(mappedMenuRecords)

        AuthContext.runAsSystem {
            mappedMenuService.save(menu("alice-menu", "user\$alice"))
            mappedMenuService.save(menu("admin-menu", ADMIN_WS))
        }

        val aliceRef = EntityRef.create("menu", "user__alice:alice-menu")
        val adminRef = EntityRef.create("menu", "admin__ops:admin-menu")

        AuthContext.runAs("bob", listOf(AuthRole.USER)) {
            assertThat(mappedRecords.getAtt(aliceRef, "permissions._has.Read?bool").asBoolean()).isFalse()
            assertThat(mappedRecords.getAtt(aliceRef, "permissions._has.Write?bool").asBoolean()).isFalse()
            assertThat(mappedRecords.getAtt(aliceRef, "permissions._has.Delete?bool").asBoolean()).isFalse()
            assertThat(mappedRecords.getAtt(adminRef, "permissions._has.Write?bool").asBoolean()).isFalse()
            assertThat(mappedRecords.getAtt(adminRef, "permissions._has.Delete?bool").asBoolean()).isFalse()
            assertThatThrownBy { mappedMenuRecords.delete("user__alice:alice-menu") }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")
            assertThatThrownBy { mappedMenuRecords.delete("admin__ops:admin-menu") }
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessageContaining("can't delete menu")
        }

        AuthContext.runAs("alice", listOf(AuthRole.USER)) {
            assertThat(mappedRecords.getAtt(aliceRef, "permissions._has.Read?bool").asBoolean()).isTrue()
            assertThat(mappedRecords.getAtt(aliceRef, "permissions._has.Write?bool").asBoolean()).isTrue()
            assertThat(mappedRecords.getAtt(aliceRef, "permissions._has.Delete?bool").asBoolean()).isTrue()
            assertThat(mappedMenuRecords.delete("user__alice:alice-menu")).isEqualTo(DelStatus.OK)
            assertThat(mappedMenuService.getMenu(IdInWs.create("user\$alice", "alice-menu"))).isEmpty()
        }

        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            assertThat(mappedRecords.getAtt(adminRef, "permissions._has.Write?bool").asBoolean()).isTrue()
            assertThat(mappedRecords.getAtt(adminRef, "permissions._has.Delete?bool").asBoolean()).isTrue()
            assertThat(mappedMenuRecords.delete("admin__ops:admin-menu")).isEqualTo(DelStatus.OK)
            assertThat(mappedMenuService.getMenu(IdInWs.create(ADMIN_WS, "admin-menu"))).isEmpty()
        }
    }

    private fun assertPerms(ref: EntityRef, read: Boolean, write: Boolean, delete: Boolean) {
        assertThat(records.getAtt(ref, "permissions._has.Read?bool").asBoolean()).isEqualTo(read)
        assertThat(records.getAtt(ref, "permissions._has.read?bool").asBoolean()).isEqualTo(read)
        assertThat(records.getAtt(ref, "permissions._has.Write?bool").asBoolean()).isEqualTo(write)
        assertThat(records.getAtt(ref, "permissions._has.write?bool").asBoolean()).isEqualTo(write)
        assertThat(records.getAtt(ref, "permissions._has.Delete?bool").asBoolean()).isEqualTo(delete)
        assertThat(records.getAtt(ref, "permissions._has.delete?bool").asBoolean()).isEqualTo(delete)
        assertThat(records.getAtt(ref, "permissions._has.Other?bool").asBoolean()).isFalse()
    }

    private fun menu(id: String, workspace: String): MenuDto {
        return MenuDto.create()
            .withId(id)
            .withWorkspace(workspace)
            .withVersion(1)
            .withAuthorities(listOf("GROUP_EVERYONE"))
            .build()
    }
}

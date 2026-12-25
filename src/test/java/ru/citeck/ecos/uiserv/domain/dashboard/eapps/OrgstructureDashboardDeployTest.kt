package ru.citeck.ecos.uiserv.domain.dashboard.eapps

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import ru.citeck.ecos.apps.app.domain.handler.ArtifactDeployMeta
import ru.citeck.ecos.apps.app.service.LocalAppService
import ru.citeck.ecos.commons.data.ObjectData
import ru.citeck.ecos.context.lib.auth.AuthContext
import ru.citeck.ecos.context.lib.auth.AuthRole
import ru.citeck.ecos.model.lib.utils.ModelUtils
import ru.citeck.ecos.records3.RecordsService
import ru.citeck.ecos.records3.record.atts.dto.RecordAtts
import ru.citeck.ecos.records3.record.dao.query.dto.query.RecordsQuery
import ru.citeck.ecos.uiserv.Application
import ru.citeck.ecos.uiserv.domain.dashdoard.api.records.DashboardRecords
import ru.citeck.ecos.uiserv.domain.dashdoard.dto.DashboardDto
import ru.citeck.ecos.uiserv.domain.dashdoard.eapps.DashboardArtifactHandler
import ru.citeck.ecos.uiserv.domain.dashdoard.service.DashboardService
import ru.citeck.ecos.webapp.api.entity.EntityRef
import ru.citeck.ecos.webapp.lib.spring.test.extension.EcosSpringExtension

@ExtendWith(EcosSpringExtension::class)
@SpringBootTest(classes = [Application::class])
class OrgstructureDashboardDeployTest {

    companion object {
        private const val DASHBOARD_ID = "orgstructure-dashboard"
        private const val SCOPE = "orgstructure"
        private val TYPE_REF = ModelUtils.getTypeRef(DASHBOARD_ID)
    }

    @Autowired
    lateinit var dashboardArtifactHandler: DashboardArtifactHandler

    @Autowired
    lateinit var dashboardService: DashboardService

    @Autowired
    lateinit var recordsService: RecordsService

    @Autowired
    lateinit var localAppService: LocalAppService

    @AfterEach
    fun tearDown() {
        AuthContext.runAsSystem {
            dashboardService.getAllDashboards().forEach {
                dashboardService.removeDashboard(it.id, it.workspace)
            }
        }
    }

    @Test
    fun `clean install deploys v2-only orgstructure dashboard`() {
        val artifact = readBundledOrgstructureDashboard()

        deployWithSourceType(artifact, "", "APPLICATION")

        val stored = dashboardService.getDashboardWithMeta(DASHBOARD_ID, "").orElseThrow()
        assertThat(stored.meta.creator).isEqualTo(AuthContext.SYSTEM_AUTH.getUser())
        assertThat(stored.meta.modifier).isEqualTo(AuthContext.SYSTEM_AUTH.getUser())

        val config = stored.entity.config.getData().asJson()
        assertThat(config.has("layouts")).isFalse()
        assertThat(config.has("mobile")).isFalse()
        assertThat(config.path("version").asText()).isEqualTo("v2")
        assertThat(config.at("/v2/widgets/0/props/config/title/ru").asText()).isEqualTo("Профиль")
        assertThat(config.at("/v2/widgets/0/props/config/title/en").asText()).isEqualTo("Profile")
    }

    @Test
    fun `unmodified default orgstructure dashboard is upgraded on application redeploy`() {
        val legacyDashboard = buildLegacyOrgstructureDashboard()
        deployWithSourceType(legacyDashboard, "", "APPLICATION")

        val before = dashboardService.getDashboardWithMeta(DASHBOARD_ID, "").orElseThrow()
        assertThat(before.meta.modifier).isEqualTo(AuthContext.SYSTEM_AUTH.getUser())
        assertThat(before.entity.config.getData().asJson().has("layouts")).isTrue()

        val updatedArtifact = readBundledOrgstructureDashboard()
        deployWithSourceType(updatedArtifact, "", "APPLICATION")

        val after = dashboardService.getDashboardWithMeta(DASHBOARD_ID, "").orElseThrow()
        val afterConfig = after.entity.config.getData().asJson()
        assertThat(afterConfig.has("layouts")).isFalse()
        assertThat(afterConfig.has("mobile")).isFalse()
        assertThat(afterConfig.at("/v2/widgets/0/props/config/title/ru").asText()).isEqualTo("Профиль")
        assertThat(afterConfig.at("/v2/widgets/0/props/config/htmlString/ru").asText())
            .contains("Пользователь не выбран")
    }

    @Test
    fun `admin-modified global orgstructure dashboard is preserved on application and local redeploy`() {
        deployWithSourceType(buildLegacyOrgstructureDashboard(), "", "APPLICATION")

        val customConfig = ObjectData.create(
            """
            {
              "version": "v2",
              "v2": {
                "widgets": [
                  {
                    "id": "d25c721c-e391-4ec9-894c-226d5e363964",
                    "name": "html",
                    "props": {
                      "id": "d25c721c-e391-4ec9-894c-226d5e363964",
                      "config": {
                        "title": { "ru": "Корпоративный профиль", "en": "Corporate profile" },
                        "htmlString": { "ru": "<div>Custom admin markup</div>", "en": "<div>Custom admin markup</div>" },
                        "isWysiwygMode": false
                      }
                    }
                  }
                ],
                "desktop": [],
                "mobile": []
              }
            }
            """.trimIndent()
        )

        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            val atts = RecordAtts(EntityRef.valueOf("dashboard@$DASHBOARD_ID"))
            atts.setAtt("config", customConfig)
            recordsService.mutate(atts)
        }

        val modified = dashboardService.getDashboardWithMeta(DASHBOARD_ID, "").orElseThrow()
        assertThat(modified.meta.modifier).isEqualTo("admin")

        // Simulated ecos-apps APPLICATION redeploy with updated JSON must not overwrite admin edits
        deployWithSourceType(readBundledOrgstructureDashboard(), "", "APPLICATION")
        // Local classpath redeploy (empty sourceType) must also preserve admin edits
        localAppService.deployLocalArtifacts("ui/dashboard")

        val after = dashboardService.getDashboardWithMeta(DASHBOARD_ID, "").orElseThrow()
        assertThat(after.meta.modifier).isEqualTo("admin")
        assertThat(after.entity.config.getData().asJson().at("/v2/widgets/0/props/config/title/ru").asText())
            .isEqualTo("Корпоративный профиль")
        assertThat(after.entity.config.getData().asJson().at("/v2/widgets/0/props/config/htmlString/ru").asText())
            .isEqualTo("<div>Custom admin markup</div>")
    }

    @Test
    fun `explicit user and ecos-app deploys still update global orgstructure dashboard`() {
        deployWithSourceType(buildLegacyOrgstructureDashboard(), "", "APPLICATION")

        AuthContext.runAs("irina.prudnikova", listOf(AuthRole.ADMIN)) {
            val atts = RecordAtts(EntityRef.valueOf("dashboard@$DASHBOARD_ID"))
            atts.setAtt("config", ObjectData.create("""{"version":"v2","v2":{"widgets":[],"desktop":[],"mobile":[]}}"""))
            recordsService.mutate(atts)
        }

        val userReplay = readBundledOrgstructureDashboard().copy()
            .withConfig(ObjectData.create("""{"version":"v2","v2":{"marker":"from-user-replay"}}"""))
            .build()
        deployWithSourceType(userReplay, "", "USER")
        assertThat(
            dashboardService.getDashboardById(DASHBOARD_ID, "").orElseThrow()
                .config.getData().asJson().at("/v2/marker").asText()
        ).isEqualTo("from-user-replay")

        // Admin edits again, then ECOS_APP bundle deploy arrives and must be allowed
        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            val atts = RecordAtts(EntityRef.valueOf("dashboard@$DASHBOARD_ID"))
            atts.setAtt("config", ObjectData.create("""{"version":"v2","v2":{"marker":"admin-edit-2"}}"""))
            recordsService.mutate(atts)
        }

        val ecosAppBundle = readBundledOrgstructureDashboard().copy()
            .withConfig(ObjectData.create("""{"version":"v2","v2":{"marker":"from-ecos-app"}}"""))
            .build()
        deployWithSourceType(ecosAppBundle, "", "ECOS_APP")
        assertThat(
            dashboardService.getDashboardById(DASHBOARD_ID, "").orElseThrow()
                .config.getData().asJson().at("/v2/marker").asText()
        ).isEqualTo("from-ecos-app")
    }

    @Test
    fun `workspace copy of orgstructure dashboard is unaffected by global application redeploy`() {
        deployWithSourceType(buildLegacyOrgstructureDashboard(), "", "APPLICATION")

        val wsId = "corpport-workspace"
        val wsConfig = ObjectData.create("""{"version":"v2","v2":{"marker":"corpport-custom"}}""")
        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            val wsDash = RecordAtts(EntityRef.valueOf("dashboard@"))
            wsDash.setAtt("id", "corpport-orgstructure-dashboard")
            wsDash.setAtt("typeRef", TYPE_REF.toString())
            wsDash.setAtt("scope", SCOPE)
            wsDash.setAtt("workspace", wsId)
            wsDash.setAtt("config", wsConfig)
            recordsService.mutate(wsDash)
        }

        // Global APPLICATION redeploy upgrades the unmodified global dashboard
        // and leaves the workspace-specific copy intact
        deployWithSourceType(readBundledOrgstructureDashboard(), "", "APPLICATION")

        val globalDash = queryDashboard(workspace = "")
        assertThat(globalDash.id).isEqualTo(DASHBOARD_ID)
        assertThat(globalDash.config.getData().asJson().at("/v2/widgets/0/props/config/title/ru").asText())
            .isEqualTo("Профиль")

        val wsDash = queryDashboard(workspace = wsId)
        assertThat(wsDash.workspace).isEqualTo(wsId)
        assertThat(wsDash.config.getData().asJson().at("/v2/marker").asText())
            .isEqualTo("corpport-custom")
    }

    @Test
    fun `other dashboards keep existing application deployment behavior`() {
        val otherInitial = DashboardDto.create()
            .withId("base-type-dashboard")
            .withTypeRef(ModelUtils.getTypeRef("base"))
            .withConfig(ObjectData.create("""{"version":"v2","v2":{"marker":"v1"}}"""))
            .build()
        deployWithSourceType(otherInitial, "", "APPLICATION")

        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            val atts = RecordAtts(EntityRef.valueOf("dashboard@base-type-dashboard"))
            atts.setAtt("config", ObjectData.create("""{"version":"v2","v2":{"marker":"admin-custom"}}"""))
            recordsService.mutate(atts)
        }

        val otherUpdated = otherInitial.copy()
            .withConfig(ObjectData.create("""{"version":"v2","v2":{"marker":"v2"}}"""))
            .build()
        deployWithSourceType(otherUpdated, "", "APPLICATION")

        val stored = dashboardService.getDashboardById("base-type-dashboard", "").orElseThrow()
        assertThat(stored.config.getData().asJson().at("/v2/marker").asText()).isEqualTo("v2")
    }

    private fun deployWithSourceType(dashboard: DashboardDto, workspace: String, sourceType: String) {
        val meta = ArtifactDeployMeta.create()
            .withSourceType(sourceType)
            .withWorkspace(workspace)
            .build()
        ArtifactDeployMeta.doWithMeta(meta) {
            dashboardArtifactHandler.deployArtifact(dashboard, workspace)
        }
    }

    private fun readBundledOrgstructureDashboard(): DashboardDto {
        return localAppService.readLocalArtifacts("ui/dashboard", DashboardDto::class.java)
            .first { it.id == DASHBOARD_ID }
    }

    private fun buildLegacyOrgstructureDashboard(): DashboardDto {
        return DashboardDto.create()
            .withId(DASHBOARD_ID)
            .withTypeRef(TYPE_REF)
            .withScope(SCOPE)
            .withConfig(
                ObjectData.create(
                    """
                    {
                      "layouts": [
                        {
                          "id": "layout_8778ea07-af49-4075-a664-2ac04aeacf3b",
                          "type": "1-column",
                          "columns": [
                            {
                              "widgets": [
                                {
                                  "id": "d25c721c-e391-4ec9-894c-226d5e363964",
                                  "name": "html",
                                  "props": {
                                    "id": "d25c721c-e391-4ec9-894c-226d5e363964",
                                    "config": {
                                      "title": { "ru": "Профиль пользователя", "en": "User profile" },
                                      "htmlString": { "ru": "<div>Откройте профиль пользователя</div>", "en": "<div>Open a user profile</div>" },
                                      "isWysiwygMode": false
                                    }
                                  }
                                }
                              ]
                            }
                          ]
                        }
                      ],
                      "mobile": [],
                      "version": "v2",
                      "v2": {
                        "widgets": [
                          {
                            "id": "d25c721c-e391-4ec9-894c-226d5e363964",
                            "name": "html",
                            "props": {
                              "id": "d25c721c-e391-4ec9-894c-226d5e363964",
                              "config": {
                                "title": { "ru": "Профиль пользователя", "en": "User profile" },
                                "htmlString": { "ru": "<div>Откройте профиль пользователя</div>", "en": "<div>Open a user profile</div>" },
                                "isWysiwygMode": false
                              }
                            }
                          }
                        ],
                        "desktop": [],
                        "mobile": []
                      }
                    }
                    """.trimIndent()
                )
            )
            .build()
    }

    private fun queryDashboard(workspace: String): DashboardDto {
        val query = DashboardRecords.Query().apply {
            this.typeRef = TYPE_REF
            this.scope = SCOPE
            this.workspace = workspace
        }
        return AuthContext.runAsSystem {
            recordsService.queryOne(
                RecordsQuery.create()
                    .withSourceId(DashboardRecords.ID)
                    .withQuery(query)
                    .build(),
                DashboardDto::class.java
            )!!
        }
    }
}

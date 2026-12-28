package ru.citeck.ecos.uiserv.domain.menu.api.records

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.access.AccessDeniedException
import ru.citeck.ecos.context.lib.auth.AuthContext
import ru.citeck.ecos.context.lib.auth.AuthRole
import ru.citeck.ecos.model.lib.workspace.IdInWs
import ru.citeck.ecos.records3.RecordsService
import ru.citeck.ecos.uiserv.Application
import ru.citeck.ecos.uiserv.domain.menu.service.MenuService
import ru.citeck.ecos.webapp.api.entity.EntityRef
import ru.citeck.ecos.webapp.lib.spring.context.WorkspaceApiMock
import ru.citeck.ecos.webapp.lib.spring.test.extension.EcosSpringExtension
import java.util.UUID

@ExtendWith(EcosSpringExtension::class)
@SpringBootTest(classes = [Application::class])
class MenuRecordsTest {

    companion object {
        private const val RECORD_SOURCE = "menu@"
    }

    @Autowired
    private lateinit var recordsService: RecordsService

    @Autowired
    private lateinit var menuService: MenuService

    @Autowired
    private lateinit var workspaceApiMock: WorkspaceApiMock

    @BeforeEach
    fun setup() {
        menuService.getAllMenus()
            .filter { !menuService.isDefaultMenu(it.id) }
            .forEach { menuService.delete(IdInWs.create(it.workspace, it.id)) }
    }

    @Test
    fun createdAndModifiedAttributesAreReturned() {
        val id = UUID.randomUUID().toString()
        recordsService.mutate(RECORD_SOURCE, mapOf("id" to id, "authorities" to listOf("GROUP_EVERYONE")))

        val atts = recordsService.getAtts(
            RECORD_SOURCE + id,
            mapOf("created" to "_created", "modified" to "_modified")
        )

        assertThat(atts.get("created").asText()).isNotBlank()
        assertThat(atts.get("modified").asText()).isNotBlank()
    }

    @Test
    fun creatorAndModifierAttributesAreReturned() {
        val id = UUID.randomUUID().toString()
        recordsService.mutate(RECORD_SOURCE, mapOf("id" to id, "authorities" to listOf("GROUP_EVERYONE")))

        val atts = recordsService.getAtts(
            RECORD_SOURCE + id,
            mapOf("creator" to "_creator?id", "modifier" to "_modifier?id")
        )

        assertThat(atts.get("creator").asText()).isNotBlank()
        assertThat(atts.get("modifier").asText()).isNotBlank()
    }

    @Test
    fun workspaceRefReturnsCorrectEntityRef() {
        val id = UUID.randomUUID().toString()
        val ref = AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            recordsService.mutate(
                RECORD_SOURCE,
                mapOf("id" to id, "authorities" to listOf("GROUP_EVERYONE"), "workspace" to "test-ws")
            )
        }

        val wsRef = AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            recordsService.getAtt(ref, "workspaceRef?id").asText()
        }
        assertThat(wsRef).isEqualTo("emodel/workspace@test-ws")
    }

    @Test
    fun workspaceRefReturnsDefaultForGlobalMenu() {
        val id = UUID.randomUUID().toString()
        val ref = recordsService.mutate(
            RECORD_SOURCE,
            mapOf("id" to id, "authorities" to listOf("GROUP_EVERYONE"))
        )

        val wsRef = recordsService.getAtt(ref, "workspaceRef?id").asText()
        assertThat(wsRef).isEqualTo("emodel/workspace@default")
    }

    @Test
    fun `authorization enforces menu delete mutate and permissions end to end`() {
        val ws = "menu-auth-ws"
        workspaceApiMock.addMember(ws, "member")
        workspaceApiMock.addMember(ws, "manager")
        workspaceApiMock.addManager(ws, "manager")

        val globalRef = AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            recordsService.mutate(
                RECORD_SOURCE,
                mapOf("id" to "auth-global-menu", "authorities" to listOf("GROUP_EVERYONE"))
            )
        }
        val wsRef = AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            recordsService.mutate(
                RECORD_SOURCE,
                mapOf("id" to "auth-ws-menu", "workspace" to ws, "authorities" to listOf("GROUP_EVERYONE"))
            )
        }

        // Ordinary user (outsider) cannot mutate or delete global or workspace menus
        AuthContext.runAs("outsider", listOf(AuthRole.USER)) {
            assertThat(recordsService.getAtt(globalRef, "permissions._has.Read?bool").asBoolean()).isTrue()
            assertThat(recordsService.getAtt(globalRef, "permissions._has.Write?bool").asBoolean()).isFalse()
            assertThat(recordsService.getAtt(globalRef, "permissions._has.Delete?bool").asBoolean()).isFalse()

            assertThat(recordsService.getAtt(wsRef, "permissions._has.Read?bool").asBoolean()).isFalse()
            assertThat(recordsService.getAtt(wsRef, "permissions._has.Write?bool").asBoolean()).isFalse()
            assertThat(recordsService.getAtt(wsRef, "permissions._has.Delete?bool").asBoolean()).isFalse()

            assertThatThrownBy { recordsService.mutate(globalRef, mapOf("type" to "hack")) }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { recordsService.delete(globalRef) }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { recordsService.delete(wsRef) }
                .isInstanceOf(AccessDeniedException::class.java)
        }

        // Workspace member (non-manager) can read but not mutate or delete workspace menu
        AuthContext.runAs("member", listOf(AuthRole.USER)) {
            assertThat(recordsService.getAtt(wsRef, "permissions._has.Read?bool").asBoolean()).isTrue()
            assertThat(recordsService.getAtt(wsRef, "permissions._has.Write?bool").asBoolean()).isFalse()
            assertThat(recordsService.getAtt(wsRef, "permissions._has.Delete?bool").asBoolean()).isFalse()
            assertThatThrownBy { recordsService.mutate(wsRef, mapOf("type" to "hack")) }
                .isInstanceOf(AccessDeniedException::class.java)
            assertThatThrownBy { recordsService.delete(wsRef) }
                .isInstanceOf(AccessDeniedException::class.java)
        }

        // Workspace manager can mutate and delete workspace menu, but not global menu
        AuthContext.runAs("manager", listOf(AuthRole.USER)) {
            assertThat(recordsService.getAtt(wsRef, "permissions._has.Write?bool").asBoolean()).isTrue()
            assertThat(recordsService.getAtt(wsRef, "permissions._has.Delete?bool").asBoolean()).isTrue()
            assertThat(recordsService.getAtt(globalRef, "permissions._has.Write?bool").asBoolean()).isFalse()
            assertThat(recordsService.getAtt(globalRef, "permissions._has.Delete?bool").asBoolean()).isFalse()

            recordsService.mutate(wsRef, mapOf("type" to "updated-by-manager"))
            assertThat(recordsService.getAtt(wsRef, "type?str").asText()).isEqualTo("updated-by-manager")

            assertThatThrownBy { recordsService.delete(globalRef) }
                .isInstanceOf(AccessDeniedException::class.java)

            recordsService.delete(wsRef)
            assertThat(menuService.getMenu(IdInWs.create(ws, "auth-ws-menu"))).isEmpty()
        }

        // Admin can delete global menu while default menu stays protected
        AuthContext.runAs("admin", listOf(AuthRole.ADMIN)) {
            assertThat(recordsService.getAtt(globalRef, "permissions._has.Write?bool").asBoolean()).isTrue()
            assertThat(recordsService.getAtt(globalRef, "permissions._has.Delete?bool").asBoolean()).isTrue()
            recordsService.delete(globalRef)
            assertThat(menuService.getMenu(IdInWs.create("", "auth-global-menu"))).isEmpty()

            val defaultMenuRef = EntityRef.valueOf("${RECORD_SOURCE}default-menu-v1")
            if (menuService.getMenu(IdInWs.create("", "default-menu-v1")).isPresent) {
                assertThat(recordsService.getAtt(defaultMenuRef, "permissions._has.Delete?bool").asBoolean()).isFalse()
                recordsService.delete(defaultMenuRef)
                assertThat(menuService.getMenu(IdInWs.create("", "default-menu-v1"))).isPresent
            }
        }
    }
}

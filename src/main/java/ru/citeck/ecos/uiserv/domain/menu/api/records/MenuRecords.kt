package ru.citeck.ecos.uiserv.domain.menu.api.records

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonValue
import jakarta.annotation.PostConstruct
import lombok.Data
import lombok.RequiredArgsConstructor
import org.apache.commons.lang3.StringUtils
import org.jetbrains.annotations.Nullable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import ru.citeck.ecos.commons.data.ObjectData
import ru.citeck.ecos.commons.data.entity.EntityMeta
import ru.citeck.ecos.commons.json.Json.mapper
import ru.citeck.ecos.events2.type.RecordEventsService
import ru.citeck.ecos.model.lib.utils.ModelUtils
import ru.citeck.ecos.model.lib.workspace.IdInWs
import ru.citeck.ecos.model.lib.workspace.WorkspaceService
import ru.citeck.ecos.records2.RecordConstants
import ru.citeck.ecos.records2.predicate.PredicateService
import ru.citeck.ecos.records2.predicate.model.Predicate
import ru.citeck.ecos.records3.record.atts.schema.annotation.AttName
import ru.citeck.ecos.records3.record.atts.value.AttValue
import ru.citeck.ecos.records3.record.dao.AbstractRecordsDao
import ru.citeck.ecos.records3.record.dao.atts.RecordAttsDao
import ru.citeck.ecos.records3.record.dao.delete.DelStatus
import ru.citeck.ecos.records3.record.dao.delete.RecordDeleteDao
import ru.citeck.ecos.records3.record.dao.mutate.RecordMutateDtoDao
import ru.citeck.ecos.records3.record.dao.query.RecordsQueryDao
import ru.citeck.ecos.records3.record.dao.query.dto.query.RecordsQuery
import ru.citeck.ecos.records3.record.dao.query.dto.res.RecsQueryRes
import ru.citeck.ecos.uiserv.app.common.utils.WorkspaceRefPredicateUtils
import ru.citeck.ecos.uiserv.app.common.utils.WorkspaceScopingUtils
import ru.citeck.ecos.uiserv.domain.i18n.service.MessageResolver
import ru.citeck.ecos.uiserv.domain.menu.api.records.MenuRecords.MenuMutRecord
import ru.citeck.ecos.uiserv.domain.menu.dto.MenuDto
import ru.citeck.ecos.uiserv.domain.menu.dto.SubMenuDef
import ru.citeck.ecos.uiserv.domain.menu.service.MenuService
import ru.citeck.ecos.uiserv.domain.menu.service.utils.MenuWorkspaceRefs
import ru.citeck.ecos.webapp.api.authority.EcosAuthoritiesApi
import ru.citeck.ecos.webapp.api.constants.AppName
import ru.citeck.ecos.webapp.api.entity.EntityRef
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.*
import java.util.stream.Collectors

@Component
@RequiredArgsConstructor
class MenuRecords(
    private val menuService: MenuService,
    private val messageResolver: MessageResolver,
    private val authoritiesApi: EcosAuthoritiesApi,
    private val workspaceService: WorkspaceService
) : AbstractRecordsDao(),
    RecordAttsDao,
    RecordsQueryDao,
    RecordMutateDtoDao<MenuMutRecord>,
    RecordDeleteDao {

    companion object {
        const val ID = "menu"
        private const val AUTHORITIES_QUERY_LANG = "authorities"
    }

    private var recordEventsService: RecordEventsService? = null

    @PostConstruct
    fun init() {
        menuService.addOnChangeListener { before, after ->
            recordEventsService?.emitRecChanged(before, after, getId()) { MenuMutRecord(it) }
        }
    }

    override fun getId() = ID

    override fun getRecordAtts(recordId: String): MenuRecord {
        val idInWs = workspaceService.convertToIdInWs(recordId)
        if (!WorkspaceScopingUtils.isArtifactReadable(workspaceService, idInWs.workspace)) {
            return MenuRecord(MenuDto.EMPTY, null)
        }

        val withMeta = menuService.getMenuWithMeta(idInWs).orElse(null)
            ?: return MenuRecord(MenuDto.EMPTY, null)
        return MenuRecord(withMeta.entity, withMeta.meta)
    }

    override fun getRecToMutate(recordId: String): MenuMutRecord {
        return MenuMutRecord(getRecordAtts(recordId).model)
    }

    override fun queryRecords(recsQuery: RecordsQuery): RecsQueryRes<Any> {

        if (AUTHORITIES_QUERY_LANG == recsQuery.language) {
            return RecsQueryRes(ArrayList<Any>(menuService.allAuthoritiesWithMenu))
        }
        if (recsQuery.language == PredicateService.LANGUAGE_PREDICATE) {
            val predicate = recsQuery.getQuery(Predicate::class.java)
            val mappedPredicate =
                WorkspaceRefPredicateUtils.mapWorkspaceRefPredicate(
                    predicate,
                    WorkspaceRefPredicateUtils.blankOrDefaultWsRule()
                )
            val skipWorkspaceScoping =
                WorkspaceRefPredicateUtils.isWorkspaceScopingSkipAllowed(mappedPredicate)

            val records = menuService.findAllWithMeta(
                mappedPredicate,
                recsQuery.workspaces,
                recsQuery.page.maxItems,
                recsQuery.page.skipCount,
                recsQuery.sortBy,
                skipWorkspaceScoping
            ).map { MenuRecord(it.entity, it.meta) }
            val result = RecsQueryRes<Any>()
            result.setRecords(records)
            result.setTotalCount(menuService.getCount(mappedPredicate, recsQuery.workspaces, skipWorkspaceScoping))
            return result
        }
        if ("criteria" != recsQuery.language) {

            val menuQuery = recsQuery.getQueryOrNull(MenuQuery::class.java)

            if (menuQuery != null && StringUtils.isNotBlank(menuQuery.user)) {
                val menuDto = menuService.getMenuForCurrentUser(
                    menuQuery.version,
                    menuQuery.workspace ?: ""
                )
                return RecsQueryRes.of(MenuRecord(menuDto, null))
            }
        }

        val result = RecsQueryRes<Any>()
        result.setRecords(
            menuService.allMenus
                .stream()
                .map { model: MenuDto -> MenuRecord(model, null) }
                .collect(Collectors.toList())
        )
        return result
    }

    override fun saveMutatedRec(record: MenuMutRecord): String {
        require(!StringUtils.isBlank(record.id)) { "Parameter 'id' is mandatory for menu record" }
        if (MenuService.DEFAULT_MENUS.contains(record.id)) {
            record.id = UUID.randomUUID().toString()
        }
        val menu = record.build()
        // artifact-upload import: CURRENT_WS: placeholders in item refs -> target ws prefix
        val withBoundRefs = MenuWorkspaceRefs.rewrite(menu) { ref ->
            ref.withLocalId(workspaceService.replaceCurrentWsPlaceholderToWsPrefix(ref.getLocalId(), menu.workspace))
        }
        val saved = if (record.importedContent) {
            menuService.save(withBoundRefs, true)
        } else {
            menuService.save(withBoundRefs)
        }
        return addMenuWsPrefixToId(saved.id, saved.workspace)
    }

    private fun addMenuWsPrefixToId(localId: String, workspace: String): String {
        // Unlike WorkspaceService.addWsPrefixToId, menus in admin$* workspaces are NOT global —
        // they belong to their specific workspace and must carry the wsSysId prefix in their id.
        // Only truly blank/default workspaces are treated as global.
        if (workspace.isBlank() || workspace == ModelUtils.DEFAULT_WORKSPACE_ID) {
            return localId
        }
        val wsSysId = workspaceService.getWorkspaceSystemId(workspace)
        if (wsSysId.isBlank()) {
            return localId
        }
        val prefix = wsSysId + IdInWs.WS_DELIM
        return if (localId.startsWith(prefix)) {
            localId
        } else {
            prefix + localId
        }
    }

    override fun delete(recordId: String): DelStatus {
        val idInWs = workspaceService.convertToIdInWs(recordId)
        menuService.delete(idInWs)
        return if (menuService.isDefaultMenu(idInWs.id)) {
            DelStatus.PROTECTED
        } else {
            DelStatus.OK
        }
    }

    @Autowired(required = false)
    fun setRecordEventsService(recordEventsService: RecordEventsService) {
        this.recordEventsService = recordEventsService
    }

    @Data
    class MenuQuery {
        val user: String? = null
        val version: Int? = null
        val workspace: String? = null
    }

    inner class MenuRecord(
        @AttName("...") val model: MenuDto,
        @Nullable private val meta: EntityMeta?
    ) {

        @AttName("?id")
        fun getRef(): EntityRef {
            return EntityRef.create(
                AppName.UISERV,
                ID,
                addMenuWsPrefixToId(model.id, model.workspace)
            )
        }

        @AttName(RecordConstants.ATT_NOT_EXISTS)
        fun isNotExists(): Boolean {
            return model.id.isBlank()
        }

        fun getEcosType(): String {
            return "menu"
        }

        fun isDefaultMenu(): Boolean {
            return menuService.isDefaultMenu(model.id)
        }

        fun getDefaultMenuForJournal(): String {
            val messageKey = if (isDefaultMenu()) {
                "label.yes"
            } else {
                "label.no"
            }
            return messageResolver.getMessage(messageKey)
        }

        fun getPermissions(): MenuPermissions {
            val readable = model.id.isNotBlank()
            val editable = readable && !isDefaultMenu() && menuService.canWriteToWorkspace(model.workspace)
            return MenuPermissions(readable, editable)
        }

        fun getModuleId(): String {
            return model.id
        }

        fun getDisplayName(): String {
            return model.id
        }

        fun getAuthoritiesForJournal(): String {
            val authorities = model.authorities
            return authorities.stream().filter { "GROUP_EVERYONE" != it }
                .collect(Collectors.joining(", "))
        }

        @AttName(RecordConstants.ATT_CREATED)
        @Nullable
        fun getCreated(): Instant? {
            val created = meta?.created
            return if (created == null || created == Instant.EPOCH) {
                null
            } else {
                created
            }
        }

        @AttName(RecordConstants.ATT_MODIFIED)
        @Nullable
        fun getModified(): Instant? {
            val modified = meta?.modified
            return if (modified == null || modified == Instant.EPOCH) {
                null
            } else {
                modified
            }
        }

        @AttName(RecordConstants.ATT_CREATOR)
        @Nullable
        fun getCreator(): EntityRef? {
            val creator = meta?.creator
            if (creator.isNullOrBlank()) {
                return null
            }
            return authoritiesApi.getPersonRef(creator)
        }

        @AttName(RecordConstants.ATT_MODIFIER)
        @Nullable
        fun getModifier(): EntityRef? {
            val modifier = meta?.modifier
            if (modifier.isNullOrBlank()) {
                return null
            }
            return authoritiesApi.getPersonRef(modifier)
        }

        @JsonValue
        fun toJson(): Any {
            return model
        }

        fun getData(): ByteArray {
            val data = MenuWorkspaceRefs.rewrite(model) { ref ->
                ref.withLocalId(workspaceService.replaceWsPrefixToCurrentWsPlaceholder(ref.getLocalId()))
            }.copy().withWorkspace("").build()
            // json like the menu artifact, so a downloaded file can be put into an application as is
            return mapper.toPrettyStringNotNull(data).toByteArray(StandardCharsets.UTF_8)
        }
    }

    inner class MenuMutRecord(model: MenuDto?) : MenuDto.Builder(model ?: MenuDto.EMPTY) {

        private val originalId = model?.id ?: ""

        @get:JsonIgnore
        var importedContent: Boolean = false
            private set

        override fun withSubMenu(subMenu: Map<String, SubMenuDef>?): MenuDto.Builder {
            val newSubMenu = HashMap(this.subMenu)
            subMenu?.forEach { (k, v) ->
                newSubMenu[k] = v
            }
            return super.withSubMenu(newSubMenu)
        }

        fun setModuleId(moduleId: String) {
            withId(moduleId)
        }

        @JsonProperty(RecordConstants.ATT_WORKSPACE)
        fun withCtxWorkspace(workspace: String) {
            if (originalId.isNotBlank() && originalId != id) {
                withWorkspace(EntityRef.valueOf(workspace).getLocalId())
            } else {
                withWorkspace(workspaceService.getUpdatedWsInMutation(this.workspace, workspace))
            }
        }

        @JsonProperty("_content")
        fun setContent(content: List<ObjectData>) {
            importedContent = true
            val dataUriContent = content[0].get("url", "")
            val data = mapper.read(dataUriContent, ObjectData::class.java)!!
            // Exported artifacts carry "workspace": "" — it must not reset the workspace
            // of the mutation context when `_workspace` is applied before `_content`
            if (data["workspace"].asText().isBlank()) {
                data.remove("workspace")
            }
            mapper.applyData(this, data)
        }
    }

    class MenuPermissions internal constructor(
        var readable: Boolean,
        var editable: Boolean
    ) : AttValue {
        internal constructor(editable: Boolean) : this(editable, editable)

        override fun has(name: String): Boolean {
            return when {
                name.equals("Write", ignoreCase = true) -> editable
                name.equals("Delete", ignoreCase = true) -> editable
                name.equals("Read", ignoreCase = true) -> readable
                else -> false
            }
        }
    }
}

package ru.citeck.ecos.uiserv.domain.menu.service;

import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.citeck.ecos.apps.app.domain.handler.ArtifactDeployMeta;
import ru.citeck.ecos.commons.data.DataValue;
import ru.citeck.ecos.commons.json.Json;
import ru.citeck.ecos.config.lib.records.CfgRecordsDao;
import ru.citeck.ecos.context.lib.auth.AuthContext;
import ru.citeck.ecos.context.lib.auth.AuthGroup;
import ru.citeck.ecos.model.lib.workspace.IdInWs;
import ru.citeck.ecos.model.lib.workspace.WorkspaceService;
import ru.citeck.ecos.commons.data.entity.EntityMeta;
import ru.citeck.ecos.commons.data.entity.EntityWithMeta;
import ru.citeck.ecos.records2.predicate.model.Predicate;
import ru.citeck.ecos.records3.RecordsService;
import ru.citeck.ecos.records3.record.dao.query.dto.query.SortBy;
import ru.citeck.ecos.uiserv.domain.menu.dao.MenuDao;
import ru.citeck.ecos.uiserv.domain.menu.repo.MenuEntity;
import ru.citeck.ecos.uiserv.domain.menu.dto.MenuDeployArtifact;
import ru.citeck.ecos.uiserv.app.common.utils.WorkspaceScopingUtils;
import ru.citeck.ecos.uiserv.domain.menu.dto.MenuDto;
import ru.citeck.ecos.uiserv.domain.menu.dto.SubMenuDef;
import ru.citeck.ecos.uiserv.domain.menu.service.format.MenuReaderService;
import ru.citeck.ecos.uiserv.domain.menu.service.utils.WorkspaceMenuImport;

import jakarta.annotation.PostConstruct;
import ru.citeck.ecos.webapp.api.entity.EntityRef;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class MenuService {

    private static final String DEFAULT_WORKSPACE_ID = "default";

    private static final String DEFAULT_AUTHORITY = "GROUP_EVERYONE";
    private static final String DEFAULT_MENU_ID = "default-menu";
    private static final String DEFAULT_MENU_V1_ID = "default-menu-v1";
    private static final String DEFAULT_PERSONAL_WS_MENU_ID = "default-personal-ws-menu";
    private static final String DEFAULT_WS_MENU_ID = "default-ws-menu";

    private static final String DEFAULT_DATA_LISTS_ID = "default-data-lists";
    private static final String DEFAULT_TASKS_ID = "default-tasks";

    private final List<String> CONFIGS_TO_REMOVE = Collections.singletonList(
        "default-menu-for-admin-v1"
    );

    public static final List<String> DEFAULT_MENUS = Arrays.asList(
        DEFAULT_MENU_ID,
        DEFAULT_MENU_V1_ID,
        DEFAULT_PERSONAL_WS_MENU_ID,
        DEFAULT_WS_MENU_ID,
        DEFAULT_DATA_LISTS_ID,
        DEFAULT_TASKS_ID
    );

    private final MenuDao menuDao;
    private final MenuReaderService readerService;
    private final WorkspaceService workspaceService;

    private final RecordsService recordsService;

    private final List<BiConsumer<MenuDto, MenuDto>> onChangeListeners = new CopyOnWriteArrayList<>();

    @PostConstruct
    public void init() {
        CONFIGS_TO_REMOVE.forEach(cfg -> {
            MenuEntity menu = menuDao.findByExtIdAndWorkspace(cfg, "");
            if (menu != null) {
                MenuDto dtoToRemove = mapToDto(menu);
                log.info("Remove menu config: {}", Json.getMapper().toString(dtoToRemove));
                menuDao.delete(menu);
            }
        });
    }

    public List<MenuDto> findAllForWorkspace(String workspace) {
        return menuDao.findAllForWorkspace(workspace)
            .stream()
            .map(this::mapToDto)
            .collect(Collectors.toList());
    }

    public long getLastModifiedTimeMs() {
        return Optional.of(menuDao.getLastModifiedTime())
            .map(Instant::toEpochMilli)
            .orElse(0L);
    }

    public MenuDto upload(MenuDeployArtifact module) {
        return upload(module, "");
    }

    public MenuDto upload(MenuDeployArtifact module, String workspace) {
        return upload(readMenu(module), workspace);
    }

    public MenuDto readMenu(MenuDeployArtifact module) {
        return readerService.readMenu(module.getData(), module.getFilename());
    }

    public MenuDto upload(MenuDto menu, String workspace) {

        // Handler-provided workspace is authoritative — override whatever the JSON payload
        // embedded to avoid a ws="" deploy silently persisting under a JSON-embedded workspace.
        MenuDto menuDto = mergeAutomaticWorkspaceMenus(menu.copy().withWorkspace(workspace).build());

        MenuDto menuBefore = null;
        MenuEntity entityBefore = menuDao.findByExtIdAndWorkspace(menuDto.getId(), normalizeWorkspace(menuDto.getWorkspace()));
        if (entityBefore != null) {
            menuBefore = mapToDto(entityBefore);
        }

        MenuEntity entity = mapToEntity(menuDto);
        MenuDto result = mapToDto(menuDao.save(entity));

        for (BiConsumer<MenuDto, MenuDto> listener : onChangeListeners) {
            listener.accept(menuBefore, result);
        }

        return result;
    }

    public Set<String> getAllAuthoritiesWithMenu() {
        return menuDao.getAllAuthoritiesWithMenu();
    }

    public long getCount(Predicate predicate, List<String> workspaces, boolean skipWorkspaceScoping) {
        Predicate predicateForQuery = WorkspaceScopingUtils.applyScoping(
            predicate, workspaces, skipWorkspaceScoping, workspaceService
        );
        return menuDao.getCount(predicateForQuery);
    }

    public List<MenuDto> getAllMenus() {
        return menuDao.findAll()
            .stream()
            .map(this::mapToDto)
            .collect(Collectors.toList());
    }

    public Optional<MenuDto> getMenu(IdInWs menuId) {
        if (StringUtils.isBlank(menuId.getId())) {
            return Optional.empty();
        }
        return Optional.ofNullable(menuDao.findByExtIdAndWorkspace(menuId.getId(), normalizeWorkspace(menuId.getWorkspace())))
            .map(this::mapToDto);
    }

    public Optional<EntityWithMeta<MenuDto>> getMenuWithMeta(IdInWs menuId) {
        if (StringUtils.isBlank(menuId.getId())) {
            return Optional.empty();
        }
        return Optional.ofNullable(menuDao.findByExtIdAndWorkspace(menuId.getId(), normalizeWorkspace(menuId.getWorkspace())))
            .map(this::mapToDtoWithMeta);
    }

    public List<EntityWithMeta<MenuDto>> findAllWithMeta(Predicate predicate, List<String> workspaces, int max, int skip, List<SortBy> sort, boolean skipWorkspaceScoping) {
        Predicate predicateForQuery = WorkspaceScopingUtils.applyScoping(
            predicate, workspaces, skipWorkspaceScoping, workspaceService
        );
        return menuDao.findAll(predicateForQuery, max, skip, sort).stream()
            .map(this::mapToDtoWithMeta)
            .collect(Collectors.toList());
    }

    private EntityWithMeta<MenuDto> mapToDtoWithMeta(MenuEntity entity) {
        EntityMeta meta = EntityMeta.create()
            .withCreated(entity.getCreatedDate())
            .withCreator(entity.getCreatedBy())
            .withModified(entity.getLastModifiedDate())
            .withModifier(entity.getLastModifiedBy())
            .build();
        return new EntityWithMeta<>(mapToDto(entity), meta);
    }

    private MenuEntity mapToEntity(MenuDto menuDto) {

        String workspace = normalizeWorkspace(menuDto.getWorkspace());
        MenuEntity entity = menuDao.findByExtIdAndWorkspace(menuDto.getId(), workspace);
        if (entity == null) {
            entity = new MenuEntity();
            entity.setExtId(menuDto.getId());
        }

        entity.setTenant("");
        entity.setType(menuDto.getType());
        entity.setAuthorities(new ArrayList<>(menuDto.getAuthorities()));
        entity.setVersion(menuDto.getVersion());
        entity.setItems(Json.getMapper().toString(menuDto.getSubMenu()));
        entity.setWorkspace(workspace);

        return entity;
    }

    private static String normalizeWorkspace(String workspace) {
        if (StringUtils.isBlank(workspace) || DEFAULT_WORKSPACE_ID.equals(workspace)) {
            return "";
        }
        return workspace;
    }

    private MenuDto mapToDto(MenuEntity entity) {

        if (entity == null) {
            return null;
        }

        return MenuDto.create()
            .withId(entity.getExtId())
            .withType(entity.getType())
            .withAuthorities(new ArrayList<>(entity.getAuthorities()))
            .withSubMenu(Json.getMapper().read(entity.getItems(), SubMenus.class))
            .withVersion(entity.getVersion())
            .withWorkspace(entity.getWorkspace())
            .build();
    }

    public MenuDto getMenuForCurrentUser(Integer version) {
        return getMenuForCurrentUser(version, "");
    }

    public MenuDto getMenuForCurrentUser(Integer version, String workspace) {

        String userName = AuthContext.getCurrentUser();
        if (!canUserSearchMenuInWorkspace(userName, workspace)) {
            return MenuDto.EMPTY;
        }

        String fixedWorkspace = DEFAULT_WORKSPACE_ID.equals(workspace) ? "" : workspace;

        List<String> userNameVariants = Collections.singletonList(userName.toLowerCase());

        MenuDto menu = findFirstByAuthorities(userNameVariants, version, fixedWorkspace)
            .orElseGet(() -> {

                Set<String> authToRequest = new HashSet<>(AuthContext.getCurrentUserWithAuthorities());

                authToRequest.removeAll(userNameVariants);
                List<String> orderedAuthorities = getOrderedAuthorities(authToRequest).stream()
                    .map(String::toLowerCase)
                    .collect(Collectors.toList());

                return findFirstByAuthorities(orderedAuthorities, version, fixedWorkspace).orElse(null);
            });
        if (menu == null) {
            menu = findDefaultMenu(version, fixedWorkspace);
        }
        return menu;
    }

    private boolean canUserSearchMenuInWorkspace(@NotNull String user, @Nullable String workspace) {
        if (StringUtils.isEmpty(workspace) || AuthContext.SYSTEM_AUTH.getUser().equals(user)) {
            return true;
        }
        return workspaceService.isUserMemberOf(user, workspace);
    }

    private boolean compareVersion(Integer v0, Integer v1) {
        if (v0 == null) {
            v0 = 0;
        }
        if (v1 == null) {
            v1 = 0;
        }
        return v0.equals(v1);
    }

    public boolean isDefaultMenu(String id) {
        return id != null && DEFAULT_MENUS.contains(id);
    }

    private Optional<MenuDto> findFirstByAuthorities(
        List<String> authorities,
        Integer version,
        String workspace
    ) {
        return authorities.stream()
            .map(it -> menuDao.findAllByAuthoritiesContains(it, workspace))
            .flatMap(List::stream)
            .filter(menu -> compareVersion(menu.getVersion(), version))
            .filter(entity -> !isDefaultMenu(entity.getExtId()))
            .map(this::mapToDto)
            .findFirst();
    }

    private List<String> getOrderedAuthorities(Set<String> userAuthorities) {

        DataValue priorityArr = recordsService.getAtt(
            EntityRef.create(CfgRecordsDao.ID, "menu-group-priority"), "value[]?json");

        List<String> priority = new ArrayList<>();
        priorityArr.forEach(v -> {
            String id = v.get("id").asText();
            if (StringUtils.isNotBlank(id)) {
                priority.add(id);
            }
        });

        Set<String> allUserAuthorities = new HashSet<>(userAuthorities);
        allUserAuthorities.remove(DEFAULT_AUTHORITY);
        priority.retainAll(allUserAuthorities);
        priority.forEach(allUserAuthorities::remove);

        List<String> orderedAuthorities = new LinkedList<>();
        orderedAuthorities.addAll(priority);
        orderedAuthorities.addAll(allUserAuthorities);
        orderedAuthorities.add(DEFAULT_AUTHORITY);

        return orderedAuthorities;
    }

    private MenuDto findDefaultMenu(Integer version, String workspace) {
        int intVersion = version != null ? version : 0;
        Optional<MenuDto> result;
        if (workspace.isEmpty()) {
            if (intVersion == 1) {
                result = getMenu(IdInWs.create(DEFAULT_MENU_V1_ID));
            } else {
                result = getMenu(IdInWs.create(DEFAULT_MENU_ID));
            }
        } else if (workspace.startsWith("user$")) {
            result = getMenu(IdInWs.create(DEFAULT_PERSONAL_WS_MENU_ID));
        } else {
            result = getMenu(IdInWs.create(DEFAULT_WS_MENU_ID));
        }
        return result.orElseThrow(() -> new RuntimeException("Cannot load default menu. Version: " + version));
    }

    public boolean canWriteToWorkspace(String workspaceId) {
        if (AuthContext.isRunAsSystemOrAdmin()) {
            return true;
        }
        if (StringUtils.isBlank(workspaceId) || workspaceService.isWorkspaceWithGlobalEntities(workspaceId)) {
            return false;
        }
        String currentUser = AuthContext.getCurrentRunAsUser();
        if (StringUtils.isBlank(currentUser)) {
            return false;
        }
        return workspaceService.getArtifactsWritePermission(currentUser, workspaceId, "menu");
    }

    private void checkWorkspaceAccess(String workspaceId, boolean newMenu) {
        checkWorkspaceAccess(workspaceId, newMenu ? "create" : "change");
    }

    private void checkWorkspaceAccess(String workspaceId, String action) {
        if (!canWriteToWorkspace(workspaceId)) {
            throw new AccessDeniedException(
                "Permission denied. You can't " + action + " menu in workspace '" + workspaceId + "'"
            );
        }
    }

    public MenuDto save(MenuDto dto) {
        return save(dto, false);
    }

    public MenuDto save(MenuDto dto, boolean imported) {

        if (dto == null) {
            throw new IllegalArgumentException("Dto cannot be null");
        }

        MenuDto fixedDto = dto;
        if (DEFAULT_WORKSPACE_ID.equals(fixedDto.getWorkspace())) {
            fixedDto = fixedDto.copy().withWorkspace("").build();
        }

        MenuDto valueBefore = null;
        MenuEntity entityBefore = menuDao.findByExtIdAndWorkspace(fixedDto.getId(), normalizeWorkspace(fixedDto.getWorkspace()));
        if (entityBefore != null && isNewMenuRequired(entityBefore, fixedDto)) {
            fixedDto = fixedDto.copy().withId(UUID.randomUUID().toString()).build();
            entityBefore = null;
        }
        if (entityBefore != null) {
            valueBefore = mapToDto(entityBefore);
        }
        checkWorkspaceAccess(fixedDto.getWorkspace(), entityBefore == null);

        if (imported) {
            fixedDto = mergeAutomaticWorkspaceMenus(fixedDto);
        }

        MenuDto result = mapToDto(menuDao.save(mapToEntity(fixedDto)));
        for (BiConsumer<MenuDto, MenuDto> listener : onChangeListeners) {
            listener.accept(valueBefore, result);
        }
        return result;
    }

    private MenuDto mergeAutomaticWorkspaceMenus(MenuDto imported) {
        String workspace = normalizeWorkspace(imported.getWorkspace());
        if (workspace.isEmpty()) {
            return imported;
        }

        String templateId = workspace.startsWith("user$") ? DEFAULT_PERSONAL_WS_MENU_ID : DEFAULT_WS_MENU_ID;
        MenuDto template = getMenu(IdInWs.create(templateId)).orElse(null);
        if (template == null) {
            return imported;
        }

        MenuDto result = imported;
        Set<String> obsoleteIds = new HashSet<>();
        boolean automaticReplay = "USER".equals(ArtifactDeployMeta.getThreadMeta().getSourceType());
        for (MenuEntity candidate : menuDao.findAllByAuthoritiesContains(DEFAULT_AUTHORITY.toLowerCase(Locale.ROOT), workspace)) {
            MenuDto existing = mapToDto(candidate);
            MenuDto merged = WorkspaceMenuImport.mergeAutomaticMenu(result, existing, template);
            if (merged != null) {
                result = merged;
                obsoleteIds.add(candidate.getExtId());
            } else if (automaticReplay) {
                // A previously generated USER artifact can be replayed after its menu was merged.
                // Keep the customized menu, while app imports retain their explicit artifact ID.
                merged = WorkspaceMenuImport.mergeAutomaticMenu(existing, result, template);
                if (merged != null) {
                    obsoleteIds.add(result.getId());
                    result = merged;
                }
            }
        }

        obsoleteIds.remove(result.getId());
        for (String obsoleteId : obsoleteIds) {
            menuDao.deleteByExtIdAndWorkspace(obsoleteId, workspace);
        }
        return result;
    }

    private boolean isNewMenuRequired(@NotNull MenuEntity before, MenuDto newConfig) {
        if (AuthContext.isRunAsSystem()) {
            return false;
        }
        String workspaceBefore = before.getWorkspace();
        if (StringUtils.isBlank(workspaceBefore)) {
            workspaceBefore = "";
        }
        if (!Objects.equals(workspaceBefore, newConfig.getWorkspace())) {
            return true;
        }
        return isMenuAuthoritiesForEveryone(before.getAuthorities())
            && !isMenuAuthoritiesForEveryone(newConfig.getAuthorities());
    }

    private boolean isMenuAuthoritiesForEveryone(List<String> authorities) {
        return authorities == null
            || authorities.isEmpty()
            || (authorities.size() == 1
                && (authorities.getFirst() == null || AuthGroup.EVERYONE.equals(authorities.getFirst()))
        );
    }

    public void delete(IdInWs menuId) {
        if (menuId == null || StringUtils.isBlank(menuId.getId())) {
            return;
        }
        String workspace = normalizeWorkspace(menuId.getWorkspace());
        checkWorkspaceAccess(workspace, "delete");
        if (isDefaultMenu(menuId.getId())) {
            return;
        }
        menuDao.deleteByExtIdAndWorkspace(menuId.getId(), workspace);
    }

    public void addOnChangeListener(BiConsumer<MenuDto, MenuDto> listener) {
        onChangeListeners.add(listener);
    }

    public static class SubMenus extends HashMap<String, SubMenuDef> {
    }
}

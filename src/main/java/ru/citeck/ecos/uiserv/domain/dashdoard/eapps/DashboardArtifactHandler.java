package ru.citeck.ecos.uiserv.domain.dashdoard.eapps;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;
import org.springframework.stereotype.Component;
import ru.citeck.ecos.apps.app.domain.handler.ArtifactDeployMeta;
import ru.citeck.ecos.apps.app.domain.handler.WsAwareArtifactHandler;
import ru.citeck.ecos.context.lib.auth.AuthContext;
import ru.citeck.ecos.model.lib.workspace.WorkspaceService;
import ru.citeck.ecos.model.lib.workspace.WorkspaceServiceExtensionsKt;
import ru.citeck.ecos.uiserv.domain.dashdoard.dto.DashboardDto;
import ru.citeck.ecos.uiserv.domain.dashdoard.service.DashboardService;
import ru.citeck.ecos.uiserv.domain.dashdoard.service.utils.DashboardWorkspaceRefs;
import ru.citeck.ecos.webapp.api.entity.EntityRef;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BiConsumer;

@Slf4j
@Component
@RequiredArgsConstructor
public class DashboardArtifactHandler implements WsAwareArtifactHandler<DashboardDto> {

    private static final String ORGSTRUCTURE_DASHBOARD_ID = "orgstructure-dashboard";
    private static final String DEFAULT_WORKSPACE_ID = "default";
    private static final String SOURCE_TYPE_APPLICATION = "APPLICATION";

    private final DashboardService dashboardService;
    private final WorkspaceService workspaceService;

    @Override
    public void deployArtifact(@NotNull DashboardDto module, @NotNull String workspace) {
        log.info("Dashboard artifact received: {} {}", module.getId(), module.getTypeRef());
        ArtifactDeployMeta deployMeta = ArtifactDeployMeta.getThreadMeta();
        Set<EntityRef> coDeployedRefs = new HashSet<>(deployMeta.getCoDeployedArtifacts());
        AuthContext.runAsSystemJ(() -> {
            DashboardDto bound = DashboardWorkspaceRefs.rewrite(module, ref ->
                WorkspaceServiceExtensionsKt.bindRefToWorkspace(workspaceService, ref, workspace, coDeployedRefs)
            );
            DashboardDto toSave = bound.copy().withWorkspace(workspace).build();
            if (shouldPreserveUserEditsOnDeploy(toSave, deployMeta)) {
                boolean saved = dashboardService.saveDashboardIfNotUserModified(toSave).isPresent();
                if (!saved) {
                    log.info(
                        "Preserving user-customized global dashboard '{}' during {} deploy",
                        toSave.getId(),
                        deployMeta.getSourceType()
                    );
                }
                return;
            }
            dashboardService.saveDashboard(toSave);
        });
    }

    private boolean shouldPreserveUserEditsOnDeploy(
        DashboardDto dashboard,
        ArtifactDeployMeta deployMeta
    ) {
        if (!ORGSTRUCTURE_DASHBOARD_ID.equals(dashboard.getId())) {
            return false;
        }
        if (!isGlobalWorkspace(dashboard.getWorkspace()) || !dashboard.getAuthority().isBlank()) {
            return false;
        }
        String sourceType = deployMeta.getSourceType();
        return sourceType == null || sourceType.isBlank() || SOURCE_TYPE_APPLICATION.equals(sourceType);
    }

    private boolean isGlobalWorkspace(String workspace) {
        return workspace == null || workspace.isBlank() || DEFAULT_WORKSPACE_ID.equals(workspace);
    }

    @Override
    public void deleteArtifact(@NotNull String artifactId, @NotNull String workspace) {
        dashboardService.removeDashboard(artifactId, workspace);
    }

    @Override
    public void listenChanges(@NotNull BiConsumer<DashboardDto, String> consumer) {
        dashboardService.addChangeListener((before, after) -> {
            if (after != null) {
                String workspace = after.getWorkspace();
                DashboardDto stripped = DashboardWorkspaceRefs.rewrite(after, ref ->
                    ref.withLocalId(workspaceService.replaceWsPrefixToCurrentWsPlaceholder(ref.getLocalId()))
                );
                consumer.accept(stripped.copy().withWorkspace("").build(), workspace);
            }
        });
    }

    @NotNull
    @Override
    public String getArtifactType() {
        return "ui/dashboard";
    }
}

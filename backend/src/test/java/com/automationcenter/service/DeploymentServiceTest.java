package com.automationcenter.service;

import com.automationcenter.config.RabbitMQConfig;
import com.automationcenter.dto.infisical.InfisicalSecret;
import com.automationcenter.dto.machine.SshCommandResponse;
import com.automationcenter.entity.*;
import com.automationcenter.repository.DeploymentRepository;
import com.automationcenter.repository.MachineRepository;
import com.automationcenter.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Covers the SSH-driven deployment pipeline in {@link DeploymentService#executeAsync}
 * with {@link SshService} mocked at the seam — no real network/SSH involved.
 */
@ExtendWith(MockitoExtension.class)
class DeploymentServiceTest {

    @Mock private DeploymentRepository deploymentRepository;
    @Mock private UserRepository userRepository;
    @Mock private MachineService machineService;
    @Mock private MachineRepository machineRepository;
    @Mock private SshService sshService;
    @Mock private LogService logService;
    @Mock private RabbitTemplate rabbitTemplate;
    @Mock private CloudflareService cloudflareService;
    @Mock private LogBroadcaster logBroadcaster;
    @Mock private InfisicalService infisicalService;
    @Mock private VolumeBackupService volumeBackupService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private DeploymentService service;
    private Machine machine;
    private Deployment deployment;

    private static final Long DEPLOYMENT_ID = 100L;
    private static final Long MACHINE_ID = 5L;
    private static final Long OWNER_ID = 1L;

    @BeforeEach
    void setUp() {
        service = new DeploymentService(deploymentRepository, userRepository, machineService,
                machineRepository, sshService, logService, rabbitTemplate, objectMapper,
                cloudflareService, logBroadcaster, infisicalService, volumeBackupService);
        // Real 60s/3s polling would make the health-gate test take a full minute; shrink it.
        ReflectionTestUtils.setField(service, "healthCheckTimeoutMs", 200L);
        ReflectionTestUtils.setField(service, "healthCheckIntervalMs", 40L);

        machine = Machine.builder().id(MACHINE_ID).name("prod-1").host("h").port(22)
                .sshUser("root").privateKey("key").tunnelType(TunnelType.DIRECT).build();
        User owner = User.builder().id(OWNER_ID).email("o@example.com").name("Owner").role(Role.USER).build();
        deployment = Deployment.builder().id(DEPLOYMENT_ID).name("widgets").type(DeploymentType.REPOSITORY)
                .repositoryUrl("https://github.com/acme/widgets.git").branch("main")
                .machine(machine).owner(owner).status(DeploymentStatus.PENDING).build();

        lenient().when(deploymentRepository.findById(DEPLOYMENT_ID)).thenReturn(Optional.of(deployment));
        lenient().when(deploymentRepository.save(any(Deployment.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(machineRepository.findById(MACHINE_ID)).thenReturn(Optional.of(machine));
        lenient().when(userRepository.findById(OWNER_ID)).thenReturn(Optional.of(owner));
        lenient().when(deploymentRepository
                        .findTopByNameAndRepositoryUrlAndMachine_IdAndTypeAndStatusAndIdLessThanOrderByIdDesc(
                                any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.empty());
        lenient().when(deploymentRepository
                        .findTopByNameAndMachine_IdAndTypeAndStatusAndIdLessThanOrderByIdDesc(
                                any(), any(), any(), any(), any()))
                .thenReturn(Optional.empty());

        SshCommandResponse ok = new SshCommandResponse("ok", "", 0);
        lenient().when(sshService.execute(any(Machine.class), anyString())).thenReturn(ok);
        lenient().when(sshService.execute(any(Machine.class), anyString(), anyLong())).thenReturn(ok);
        lenient().when(sshService.execute(any(Machine.class), anyString(), anyLong(), any())).thenReturn(ok);
        lenient().when(sshService.longTimeoutSeconds()).thenReturn(1800L);
        lenient().when(sshService.writeFileViaShell(any(Machine.class), anyString(), anyString())).thenReturn(ok);

        lenient().when(sshService.execute(any(Machine.class), eq("echo $HOME")))
                .thenReturn(new SshCommandResponse("/home/svc\n", "", 0));
        // a version that predates project tracking: compose reports the name it derived
        lenient().when(sshService.execute(any(Machine.class), argThat(cmd -> cmd != null && cmd.contains("config 2>/dev/null"))))
                .thenReturn(new SshCommandResponse("deploy_77\n", "", 0));
        // .arise.yml absent
        lenient().when(sshService.execute(any(Machine.class), argThat(cmd -> cmd != null && cmd.contains(".arise.yml"))))
                .thenReturn(new SshCommandResponse("", "", 0));
        // stack detection: repo has a docker-compose.yml
        lenient().when(sshService.execute(any(Machine.class), argThat(cmd -> cmd != null && cmd.startsWith("ls "))))
                .thenReturn(new SshCommandResponse("docker-compose.yml", "", 0));
    }

    private void stubComposeHealth(String json) {
        lenient().when(sshService.execute(any(Machine.class), argThat(cmd -> cmd != null && cmd.contains("--format json"))))
                .thenReturn(new SshCommandResponse(json, "", 0));
    }

    @Test
    void executeAsyncHappyPathReachesSuccess() {
        stubComposeHealth("[{\"Service\":\"web\",\"State\":\"running\"}]");

        service.executeAsync(DEPLOYMENT_ID);

        assertThat(deployment.getStatus()).isEqualTo(DeploymentStatus.SUCCESS);
        assertThat(deployment.getDetectedStack()).isEqualTo("compose");
        verify(logBroadcaster).complete(DEPLOYMENT_ID);
        verify(rabbitTemplate).convertAndSend(RabbitMQConfig.DEPLOYMENT_EXCHANGE,
                RabbitMQConfig.DEPLOYMENT_ROUTING_KEY, "DEPLOYMENT_SUCCESS:" + DEPLOYMENT_ID);
    }

    @Test
    void executeAsyncMarksFailedWhenHealthGateNeverPasses() {
        stubComposeHealth("[{\"Service\":\"web\",\"State\":\"exited\",\"ExitCode\":1}]");

        service.executeAsync(DEPLOYMENT_ID);

        assertThat(deployment.getStatus()).isEqualTo(DeploymentStatus.FAILED);
        verify(rabbitTemplate).convertAndSend(RabbitMQConfig.DEPLOYMENT_EXCHANGE,
                RabbitMQConfig.DEPLOYMENT_ROUTING_KEY, "DEPLOYMENT_FAILED:" + DEPLOYMENT_ID);
    }

    // Regression: teardownPreviousDeployment stops the last-known-good version before the
    // new build runs. If the new build then fails its health gate, the old fix left the app
    // down entirely. Auto-rollback should bring the previous version back up.
    @Test
    void executeAsyncAutoRollsBackToPreviousVersionWhenHealthGateFails() {
        stubComposeHealth("[{\"Service\":\"web\",\"State\":\"exited\",\"ExitCode\":1}]");

        Deployment previousSuccess = Deployment.builder().id(77L).name("widgets")
                .type(DeploymentType.REPOSITORY).deployDir("/tmp/deploy_77").build();
        when(deploymentRepository.findTopByNameAndRepositoryUrlAndMachine_IdAndTypeAndStatusAndIdLessThanOrderByIdDesc(
                eq("widgets"), eq("https://github.com/acme/widgets.git"), eq(MACHINE_ID), eq(DeploymentType.REPOSITORY),
                eq(DeploymentStatus.SUCCESS), eq(DEPLOYMENT_ID)))
                .thenReturn(Optional.of(previousSuccess));

        service.executeAsync(DEPLOYMENT_ID);

        assertThat(deployment.getStatus()).isEqualTo(DeploymentStatus.FAILED);
        // Failed deployment's own containers get torn down so they don't linger as orphans
        // alongside the restored previous version.
        verify(sshService).execute(eq(machine), eq("cd '/home/svc/arise-apps/100' && COMPOSE_PROJECT_NAME='deploy_77' docker compose down --remove-orphans 2>&1"), anyLong());
        verify(sshService).execute(eq(machine), eq("cd '/tmp/deploy_77' && docker compose up --build -d 2>&1"), anyLong());
    }

    @Test
    void deployFromTemplateQueuesNewDeploymentWithGivenNameAndMachine() {
        Machine target = Machine.builder().id(6L).name("target-box").host("h2").port(22)
                .sshUser("root").privateKey("key").tunnelType(TunnelType.DIRECT).build();
        when(machineService.findByIdAndOwner(6L, OWNER_ID)).thenReturn(target);
        when(deploymentRepository.findByIdAndOwnerId(DEPLOYMENT_ID, OWNER_ID)).thenReturn(Optional.of(deployment));
        assignIdOnSave(200L);

        var resp = service.deployFromTemplate(DEPLOYMENT_ID, OWNER_ID, "clone-of-widgets", 6L);

        assertThat(resp.getName()).isEqualTo("clone-of-widgets");
        assertThat(resp.getMachineId()).isEqualTo(6L);
        assertThat(resp.getRepositoryUrl()).isEqualTo("https://github.com/acme/widgets.git");
        verify(rabbitTemplate).convertAndSend(RabbitMQConfig.DEPLOYMENT_RUN_EXCHANGE,
                RabbitMQConfig.DEPLOYMENT_RUN_KEY, (Object) 200L);
    }

    private void assignIdOnSave(Long id) {
        when(deploymentRepository.save(any(Deployment.class))).thenAnswer(inv -> {
            Deployment d = inv.getArgument(0);
            if (d.getId() == null) d.setId(id);
            return d;
        });
    }

    // Regression: the deploy used to run inside the HTTP request, past GitHub's 10s webhook limit.
    @Test
    void redeployQueuesInsteadOfDeployingInline() {
        when(deploymentRepository.findByIdAndOwnerId(DEPLOYMENT_ID, OWNER_ID)).thenReturn(Optional.of(deployment));
        assignIdOnSave(201L);

        assertThat(service.redeploy(DEPLOYMENT_ID, OWNER_ID).getStatus()).isEqualTo("PENDING");

        verifyNoInteractions(sshService);
        verify(rabbitTemplate).convertAndSend(RabbitMQConfig.DEPLOYMENT_RUN_EXCHANGE,
                RabbitMQConfig.DEPLOYMENT_RUN_KEY, (Object) 201L);
    }

    // Regression: the project name came from the per-deploy directory, so every redeploy
    // started with new, empty volumes.
    @Test
    void redeployKeepsTheComposeProjectSoVolumesCarryOver() {
        stubComposeHealth("[{\"Service\":\"web\",\"State\":\"running\"}]");
        stubSuccessBefore(DEPLOYMENT_ID, version(77L, "arise-widgets-50"));

        service.executeAsync(DEPLOYMENT_ID);

        assertThat(deployment.getComposeProject()).isEqualTo("arise-widgets-50");
        verify(sshService).execute(eq(machine),
                eq("cd '/home/svc/arise-apps/100' && COMPOSE_PROJECT_NAME='arise-widgets-50' docker compose up --build -d 2>&1"),
                anyLong(), any());
    }

    private Deployment version(Long id, String project) {
        return Deployment.builder().id(id).name("widgets").type(DeploymentType.REPOSITORY)
                .deployDir("/home/svc/arise-apps/" + id).composeProject(project).build();
    }

    private void stubSuccessBefore(Long beforeId, Deployment result) {
        lenient().when(deploymentRepository.findTopByNameAndRepositoryUrlAndMachine_IdAndTypeAndStatusAndIdLessThanOrderByIdDesc(
                any(), any(), any(), any(), any(), eq(beforeId))).thenReturn(Optional.ofNullable(result));
    }

    private void deployedAs(String project) {
        deployment.setStatus(DeploymentStatus.SUCCESS);
        deployment.setDeployDir("/home/svc/arise-apps/100");
        deployment.setComposeProject(project);
        when(deploymentRepository.findByIdAndOwnerId(DEPLOYMENT_ID, OWNER_ID)).thenReturn(Optional.of(deployment));
        stubSuccessBefore(Long.MAX_VALUE, deployment);
    }

    @Test
    void rollbackStartsThePreviousVersion() {
        deployedAs("p");
        stubSuccessBefore(DEPLOYMENT_ID, version(77L, "p"));
        stubComposeHealth("[{\"Service\":\"web\",\"State\":\"running\"}]");

        service.rollback(DEPLOYMENT_ID, OWNER_ID);

        assertThat(deployment.getStatus()).isEqualTo(DeploymentStatus.ROLLED_BACK);
        var order = inOrder(sshService);
        order.verify(sshService).execute(eq(machine), contains("/100' && COMPOSE_PROJECT_NAME='p' docker compose down"), anyLong());
        order.verify(sshService).execute(eq(machine), contains("/77' && COMPOSE_PROJECT_NAME='p' docker compose up --build -d"), anyLong());
    }

    @Test
    void rollbackWithoutPreviousVersionLeavesTheAppRunning() {
        deployedAs("p");

        assertThatThrownBy(() -> service.rollback(DEPLOYMENT_ID, OWNER_ID)).isInstanceOf(IllegalArgumentException.class);

        assertThat(deployment.getStatus()).isEqualTo(DeploymentStatus.SUCCESS);
        verifyNoInteractions(sshService);
    }

    @Test
    void failedRollbackRestoresTheCurrentVersion() {
        deployedAs("p");
        stubSuccessBefore(DEPLOYMENT_ID, version(77L, "p"));
        stubComposeHealth("[{\"Service\":\"web\",\"State\":\"exited\",\"ExitCode\":1}]");

        assertThatThrownBy(() -> service.rollback(DEPLOYMENT_ID, OWNER_ID)).isInstanceOf(IllegalStateException.class);

        assertThat(deployment.getStatus()).isEqualTo(DeploymentStatus.SUCCESS);
        verify(sshService).execute(eq(machine), contains("/100' && COMPOSE_PROJECT_NAME='p' docker compose up --build -d"), anyLong());
    }

    @Test
    void supersededVersionCanBeDeletedButNeitherStopsNorRollsBackTheRunningOne() {
        deployedAs("p");
        stubSuccessBefore(Long.MAX_VALUE, version(150L, "p"));

        assertThatThrownBy(() -> service.rollback(DEPLOYMENT_ID, OWNER_ID)).isInstanceOf(IllegalArgumentException.class);
        service.delete(DEPLOYMENT_ID, OWNER_ID);

        verifyNoInteractions(sshService);
        verify(deploymentRepository).delete(deployment);
    }

    @Test
    void listByOwnerReturnsAllDeploymentsForAdmin() {
        User admin = User.builder().id(OWNER_ID).role(Role.ADMIN).build();
        when(userRepository.findById(OWNER_ID)).thenReturn(Optional.of(admin));
        var pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        when(deploymentRepository.findAll(pageable))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(deployment)));

        var page = service.listByOwner(OWNER_ID, pageable);

        assertThat(page.getContent()).hasSize(1);
        verify(deploymentRepository, never()).findByOwnerId(anyLong(), eq(pageable));
    }

    @Test
    void executeAsyncStaysSuccessWhenTunnelFails() {
        deployment.setTunnelName("my-tunnel");
        deployment.setTunnelHostname("my-tunnel.example.com");
        deployment.setTunnelAppPort(8080);
        stubComposeHealth("[{\"Service\":\"web\",\"State\":\"running\"}]");
        when(cloudflareService.createTunnel(eq(OWNER_ID), any())).thenThrow(new RuntimeException("cloudflare down"));

        service.executeAsync(DEPLOYMENT_ID);

        assertThat(deployment.getStatus()).isEqualTo(DeploymentStatus.SUCCESS);
        verify(cloudflareService, never()).deleteTunnel(anyLong(), anyString());
    }

    @Test
    void executeAsyncWritesEnvFileFromInfisicalWhenConfigured() {
        deployment.setInfisicalEnvironment("dev");
        stubComposeHealth("[{\"Service\":\"web\",\"State\":\"running\"}]");
        when(infisicalService.listSecrets(eq(OWNER_ID), any(), eq("dev"), eq("/")))
                .thenReturn(List.of(new InfisicalSecret("API_KEY", "s3cr3t")));

        service.executeAsync(DEPLOYMENT_ID);

        assertThat(deployment.getStatus()).isEqualTo(DeploymentStatus.SUCCESS);
        verify(sshService).writeFileViaShell(eq(machine), eq("/home/svc/arise-apps/" + DEPLOYMENT_ID + "/.env"), eq("API_KEY=s3cr3t"));
    }

    // Regression: a config-only APPLICATION deploy has no repositoryUrl to key teardown on.
    // The fallback used to match "last SUCCESS deploy of this type on this machine" with no
    // name check, so deploying app B tore down unrelated app A's containers on the same host.
    @Test
    void applicationDeployTeardownIsScopedByNameNotJustMachineAndType() {
        deployment.setType(DeploymentType.APPLICATION);
        deployment.setRepositoryUrl(null);
        deployment.setApplicationServices("[]");
        deployment.setApplicationConfigs("[]");
        stubComposeHealth("[{\"Service\":\"web\",\"State\":\"running\"}]");

        Deployment previousSameApp = Deployment.builder().id(99L).name("widgets")
                .type(DeploymentType.APPLICATION).deployDir("/home/svc/arise-apps/99").build();
        when(deploymentRepository.findTopByNameAndMachine_IdAndTypeAndStatusAndIdLessThanOrderByIdDesc(
                eq("widgets"), eq(MACHINE_ID), eq(DeploymentType.APPLICATION), eq(DeploymentStatus.SUCCESS), eq(DEPLOYMENT_ID)))
                .thenReturn(Optional.of(previousSameApp));

        service.executeAsync(DEPLOYMENT_ID);

        assertThat(deployment.getStatus()).isEqualTo(DeploymentStatus.SUCCESS);
        verify(sshService).execute(eq(machine),
                eq("cd '/home/svc/arise-apps/99' && docker compose down --remove-orphans 2>&1"), anyLong());
    }
}

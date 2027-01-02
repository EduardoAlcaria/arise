package com.automationcenter.service;

import com.automationcenter.dto.container.ContainerDeployRequest;
import com.automationcenter.dto.machine.SshCommandResponse;
import com.automationcenter.entity.ContainerDeployment;
import com.automationcenter.entity.ContainerStatus;
import com.automationcenter.entity.Machine;
import com.automationcenter.repository.ContainerDeploymentRepository;
import com.automationcenter.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ContainerDeploymentServiceTest {

    @Mock private ContainerDeploymentRepository containerDeploymentRepository;
    @Mock private UserRepository userRepository;
    @Mock private MachineService machineService;
    @Mock private SshService sshService;
    @InjectMocks private ContainerDeploymentService service;

    private final Machine machine = Machine.builder().id(5L).name("box").build();
    private final ContainerDeployment container = ContainerDeployment.builder()
            .id(1L).name("web").image("nginx:alpine").hostPort(8090).containerPort(80).machine(machine).build();

    @Test
    void runCommandKeepsValuesOutOfTheArguments() {
        String cmd = ContainerDeploymentService.runCommand(container, Map.of("TOKEN", "s3cr3t'; rm -rf /"));

        assertThat(cmd).contains("--name 'web' -p 8090:80 --env-file").contains("'nginx:alpine'").doesNotContain("s3cr3t");
    }

    @Test
    void startRecordsTheContainerIdOrTheReasonItFailed() {
        String id = "a".repeat(64);
        when(sshService.execute(any(Machine.class), anyString(), anyLong()))
                .thenReturn(new SshCommandResponse(id + "\n", "Pulling...", 0))
                .thenReturn(new SshCommandResponse("", "port is already allocated", 125));

        service.start(container, machine, Map.of());
        assertThat(container.getStatus()).isEqualTo(ContainerStatus.RUNNING);
        assertThat(container.getContainerId()).isEqualTo(id);

        service.start(container, machine, Map.of());
        assertThat(container.getStatus()).isEqualTo(ContainerStatus.FAILED);
        assertThat(container.getError()).contains("already allocated");
    }

    @Test
    void rejectsNamesImagesAndVariablesThatCouldEscapeTheCommand() {
        for (String[] bad : new String[][]{{"a'; id", "nginx", "K"}, {"web", "--privileged", "K"}, {"web", "nginx", "K K"}}) {
            var request = new ContainerDeployRequest();
            request.setName(bad[0]);
            request.setImage(bad[1]);
            request.setEnvVars(Map.of(bad[2], "v"));
            request.setMachineId(5L);
            assertThatThrownBy(() -> service.deploy(request, 1L)).isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(sshService);
    }
}

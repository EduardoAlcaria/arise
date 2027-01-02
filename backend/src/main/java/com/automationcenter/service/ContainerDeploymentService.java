package com.automationcenter.service;

import com.automationcenter.dto.container.ContainerDeployRequest;
import com.automationcenter.dto.container.ContainerDeploymentResponse;
import com.automationcenter.entity.ContainerDeployment;
import com.automationcenter.entity.ContainerStatus;
import com.automationcenter.entity.Machine;
import com.automationcenter.entity.User;
import com.automationcenter.exception.ResourceNotFoundException;
import com.automationcenter.repository.ContainerDeploymentRepository;
import com.automationcenter.repository.UserRepository;
import com.automationcenter.util.SecretRedactor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class ContainerDeploymentService {

    private final ContainerDeploymentRepository containerDeploymentRepository;
    private final UserRepository userRepository;
    private final MachineService machineService;
    private final SshService sshService;

    public ContainerDeploymentResponse deploy(ContainerDeployRequest request, Long ownerId) {
        validate(request);
        User owner = userRepository.findById(ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        Machine machine = machineService.findByIdAndOwner(request.getMachineId(), ownerId);

        ContainerDeployment deployment = ContainerDeployment.builder()
                .name(request.getName())
                .image(request.getImage())
                .hostPort(request.getHostPort())
                .containerPort(request.getContainerPort())
                .envVars(request.getEnvVars() != null ? new HashMap<>(request.getEnvVars()) : new HashMap<>())
                .machine(machine)
                .status(ContainerStatus.PULLING)
                .owner(owner)
                .build();
        deployment = containerDeploymentRepository.save(deployment);

        // Pulling an image can outlast any HTTP timeout, so the page follows the status instead.
        ContainerDeployment saved = deployment;
        Map<String, String> env = Map.copyOf(deployment.getEnvVars());
        Thread.startVirtualThread(() -> start(saved, machine, env));
        return toResponse(deployment);
    }

    void start(ContainerDeployment deployment, Machine machine, Map<String, String> env) {
        var result = sshService.execute(machine, runCommand(deployment, env), sshService.longTimeoutSeconds());
        // stdout also carries nothing but the id: docker writes pull progress to stderr.
        String id = result.getStdout().strip();
        if (result.getExitCode() == 0 && id.matches("[0-9a-f]{64}")) {
            deployment.setContainerId(id);
            deployment.setStatus(ContainerStatus.RUNNING);
        } else {
            deployment.setError(SecretRedactor.redact((result.getStderr() == null ? "" : result.getStderr()).strip()));
            log.error("Container {} failed to start: {}", deployment.getName(), deployment.getError());
            deployment.setStatus(ContainerStatus.FAILED);
        }
        containerDeploymentRepository.save(deployment);
    }

    /** Values travel in a private env file rather than as arguments, which any local user could list. */
    static String runCommand(ContainerDeployment d, Map<String, String> env) {
        String envFile = env.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue() + "\n").collect(Collectors.joining());
        String encoded = Base64.getEncoder().encodeToString(envFile.getBytes(StandardCharsets.UTF_8));
        String ports = d.getHostPort() != null && d.getContainerPort() != null
                ? " -p " + d.getHostPort() + ":" + d.getContainerPort() : "";
        return "umask 077; f=$(mktemp) && printf '%s' '" + encoded + "' | base64 -d > \"$f\""
                + " && docker run -d --restart unless-stopped --name '" + d.getName() + "'" + ports
                + " --env-file \"$f\" '" + d.getImage() + "'; rc=$?; rm -f \"$f\"; exit $rc";
    }

    private static void validate(ContainerDeployRequest r) {
        if (!r.getName().matches("[a-zA-Z0-9][a-zA-Z0-9_.-]*")) {
            throw new IllegalArgumentException("Container name may only contain letters, digits, '_', '.' and '-'");
        }
        if (!r.getImage().matches("[a-zA-Z0-9][a-zA-Z0-9_./:@-]*")) {
            throw new IllegalArgumentException("Invalid image name");
        }
        if (r.getEnvVars() != null && r.getEnvVars().entrySet().stream().anyMatch(e ->
                !e.getKey().matches("[A-Za-z_][A-Za-z0-9_.-]*") || e.getValue() == null || e.getValue().contains("\n"))) {
            throw new IllegalArgumentException("Environment variables need a valid name and a single-line value");
        }
    }

    public List<ContainerDeploymentResponse> listByOwner(Long ownerId) {
        return containerDeploymentRepository.findByOwnerId(ownerId).stream().map(this::toResponse).toList();
    }

    public ContainerDeploymentResponse getById(Long id, Long ownerId) {
        return toResponse(findByIdAndOwner(id, ownerId));
    }

    public ContainerDeploymentResponse stop(Long id, Long ownerId) {
        ContainerDeployment deployment = findByIdAndOwner(id, ownerId);
        docker(deployment, "stop");
        deployment.setStatus(ContainerStatus.STOPPED);
        return toResponse(containerDeploymentRepository.save(deployment));
    }

    public ContainerDeploymentResponse restart(Long id, Long ownerId) {
        ContainerDeployment deployment = findByIdAndOwner(id, ownerId);
        docker(deployment, "restart");
        deployment.setStatus(ContainerStatus.RUNNING);
        return toResponse(containerDeploymentRepository.save(deployment));
    }

    public void remove(Long id, Long ownerId) {
        ContainerDeployment deployment = findByIdAndOwner(id, ownerId);
        // Nothing to remove when it never started; "no such container" means it is already gone.
        if (deployment.getContainerId() != null) {
            var result = sshService.execute(deployment.getMachine(), "docker rm -f " + deployment.getContainerId());
            if (result.getExitCode() != 0 && !result.getStderr().contains("No such container")) {
                throw new IllegalStateException("Could not remove the container: " + result.getStderr().strip());
            }
        }
        containerDeploymentRepository.delete(deployment);
    }

    public String getLogs(Long id, Long ownerId) {
        ContainerDeployment deployment = findByIdAndOwner(id, ownerId);
        if (deployment.getContainerId() == null) return "";
        return SecretRedactor.redact(docker(deployment, "logs --tail 200"));
    }

    private String docker(ContainerDeployment deployment, String command) {
        if (deployment.getContainerId() == null) {
            throw new IllegalStateException("This container never started");
        }
        // 2>&1: containers commonly log to stderr.
        var result = sshService.execute(deployment.getMachine(), "docker " + command + " " + deployment.getContainerId() + " 2>&1");
        if (result.getExitCode() != 0) {
            throw new IllegalStateException("docker " + command.split(" ")[0] + " failed: "
                    + (result.getStdout() + result.getStderr()).strip());
        }
        return result.getStdout();
    }

    private ContainerDeployment findByIdAndOwner(Long id, Long ownerId) {
        return containerDeploymentRepository.findByIdAndOwnerId(id, ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("Container deployment not found: " + id));
    }

    private ContainerDeploymentResponse toResponse(ContainerDeployment c) {
        return ContainerDeploymentResponse.builder()
                .id(c.getId())
                .name(c.getName())
                .image(c.getImage())
                .hostPort(c.getHostPort())
                .containerPort(c.getContainerPort())
                .envVars(c.getEnvVars())
                .containerId(c.getContainerId())
                .error(c.getError())
                .status(c.getStatus().name())
                .machineId(c.getMachine().getId())
                .machineName(c.getMachine().getName())
                .ownerId(c.getOwner().getId())
                .createdAt(c.getCreatedAt())
                .updatedAt(c.getUpdatedAt())
                .build();
    }
}

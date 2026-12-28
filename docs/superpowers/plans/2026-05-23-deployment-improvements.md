# Deployment Improvements Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add container health check logging after compose deploys, and wire the post-deploy webhook listener to make real HTTP calls when a `webhookUrl` is configured on a deployment.

**Architecture:** Health check is a single extra SSH command (`docker compose ps`) appended as a log after every compose-based deploy — zero new fields, zero behavioral change. Webhooks add a nullable `webhookUrl` field to `Deployment`, surfaced in the creation wizard; `PostDeployHookListener` upgrades from logging-only to making a real HTTP POST using the existing WebClient.

**Tech Stack:** Spring Boot 3.3.5 / Java 21 (backend), React 19 / TypeScript (frontend), Spring WebFlux WebClient (outbound HTTP), RabbitMQ (hooks queue already wired).

---

## File Map

| File | Change |
|---|---|
| `backend/.../entity/Deployment.java` | Add `webhookUrl` field |
| `backend/.../dto/deployment/DeploymentRequest.java` | Add `webhookUrl` field |
| `backend/.../dto/deployment/DeploymentResponse.java` | Add `webhookUrl` field |
| `backend/.../service/DeploymentService.java` | Health check after compose build; include `webhookUrl` in `toResponse` |
| `backend/.../listener/PostDeployHookListener.java` | Make real HTTP POST when `webhookUrl` is set |
| `frontend/src/types/index.ts` | Add `webhookUrl?: string` to `Deployment` |
| `frontend/src/pages/Deployments.tsx` | Add webhook URL input in creation wizard |

---

## Task 1: Add webhookUrl to Deployment entity and DTOs

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/entity/Deployment.java`
- Modify: `backend/src/main/java/com/automationcenter/dto/deployment/DeploymentRequest.java`
- Modify: `backend/src/main/java/com/automationcenter/dto/deployment/DeploymentResponse.java`

- [ ] **Step 1: Add field to entity**

Open `backend/src/main/java/com/automationcenter/entity/Deployment.java`. Add after `private String resolvedCommitSha;`:

```java
@Column(columnDefinition = "TEXT")
private String webhookUrl;
```

- [ ] **Step 2: Add field to request DTO**

Open `backend/src/main/java/com/automationcenter/dto/deployment/DeploymentRequest.java`. Add at the end of the fields (before the closing `}`):

```java
private String webhookUrl;
```

- [ ] **Step 3: Add field to response DTO**

Open `backend/src/main/java/com/automationcenter/dto/deployment/DeploymentResponse.java`. Add after `private String resolvedCommitSha;`:

```java
private String webhookUrl;
```

- [ ] **Step 4: Wire webhookUrl in DeploymentService.create() and toResponse()**

Open `backend/src/main/java/com/automationcenter/service/DeploymentService.java`.

In `create()`, after all the builder calls and before `deploymentRepository.save(builder.build())`, add:

```java
if (request.getWebhookUrl() != null && !request.getWebhookUrl().isBlank()) {
    builder.webhookUrl(request.getWebhookUrl());
}
```

In `toResponse()`, add `.webhookUrl(d.getWebhookUrl())` to the builder chain (anywhere, e.g. after `.resolvedCommitSha(...)`):

```java
.webhookUrl(d.getWebhookUrl())
```

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/automationcenter/entity/Deployment.java
git add backend/src/main/java/com/automationcenter/dto/deployment/DeploymentRequest.java
git add backend/src/main/java/com/automationcenter/dto/deployment/DeploymentResponse.java
git add backend/src/main/java/com/automationcenter/service/DeploymentService.java
git commit -m "feat(deployment): add webhookUrl field to deployment entity and DTOs"
```

---

## Task 2: Wire PostDeployHookListener to make real HTTP POST

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/listener/PostDeployHookListener.java`

The listener currently receives raw UTF-8 bytes with `deploymentId` as a string. It needs to look up the deployment, check if `webhookUrl` is set, and POST the payload.

- [ ] **Step 1: Rewrite PostDeployHookListener**

Replace the entire file with:

```java
package com.automationcenter.listener;

import com.automationcenter.config.RabbitMQConfig;
import com.automationcenter.entity.Deployment;
import com.automationcenter.repository.DeploymentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.Map;

@Component
@RequiredArgsConstructor
@Slf4j
public class PostDeployHookListener {

    private final DeploymentRepository deploymentRepository;
    private final WebClient.Builder webClientBuilder;

    @RabbitListener(queues = RabbitMQConfig.HOOKS_QUEUE)
    public void onPostDeployHook(Message message) {
        String deploymentIdStr = new String(message.getBody(), StandardCharsets.UTF_8);
        try {
            Long deploymentId = Long.parseLong(deploymentIdStr.trim());
            Deployment deployment = deploymentRepository.findById(deploymentId).orElse(null);
            if (deployment == null) {
                log.warn("[PostDeployHook] Deployment {} not found", deploymentId);
                return;
            }
            if (deployment.getWebhookUrl() == null || deployment.getWebhookUrl().isBlank()) {
                log.debug("[PostDeployHook] No webhook URL for deployment {}", deploymentId);
                return;
            }
            Map<String, Object> payload = Map.of(
                    "deploymentId", deploymentId,
                    "name", deployment.getName(),
                    "status", "SUCCESS",
                    "repositoryUrl", deployment.getRepositoryUrl() != null ? deployment.getRepositoryUrl() : "",
                    "branch", deployment.getBranch() != null ? deployment.getBranch() : "",
                    "finishedAt", deployment.getFinishedAt() != null
                            ? deployment.getFinishedAt().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME) : ""
            );
            webClientBuilder.build()
                    .post()
                    .uri(deployment.getWebhookUrl())
                    .bodyValue(payload)
                    .retrieve()
                    .bodyToMono(Void.class)
                    .block();
            log.info("[PostDeployHook] Webhook called for deployment {}: {}", deploymentId, deployment.getWebhookUrl());
        } catch (Exception e) {
            log.error("[PostDeployHook] Failed to call webhook for deployment {}: {}", deploymentIdStr, e.getMessage(), e);
        }
    }
}
```

- [ ] **Step 2: Commit**

```bash
git add backend/src/main/java/com/automationcenter/listener/PostDeployHookListener.java
git commit -m "feat(webhooks): call real HTTP endpoint on deployment success"
```

---

## Task 3: Container health check after compose deploy

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/service/DeploymentService.java`

After every successful `docker compose up --build -d`, run `docker compose ps` and append the output as an INFO log so the operator can see the container state in the DeploymentWatcher.

- [ ] **Step 1: Add health check in executeAsync (repository deploys)**

In `DeploymentService.executeAsync()`, find the section after the build command succeeds:

```java
// Stack-specific build step
String buildCmd = getBuildCommand(stack, repoDir, isWindows);
if (!buildCmd.isEmpty()) {
    appendLog(deployment, "Running build: " + buildCmd, LogLevel.INFO);
    var buildResult = sshService.execute(machine, buildCmd);
    appendLog(deployment, buildResult.getStdout(), LogLevel.INFO);
    if (buildResult.getExitCode() != 0) {
        appendLog(deployment, "Build failed: " + buildResult.getStderr(), LogLevel.ERROR);
        fail(deployment);
        return;
    }
}
```

Add the health check immediately after the `if (!buildCmd.isEmpty())` block (outside it, so it only runs on compose stacks):

```java
if ("compose".equals(stack) && !isWindows) {
    var psResult = sshService.execute(machine, "cd " + repoDir + " && docker compose ps 2>&1");
    appendLog(deployment, "--- Container status ---\n" + psResult.getStdout(), LogLevel.INFO);
}
```

- [ ] **Step 2: Add health check in executeApplicationDeploy**

In `executeApplicationDeploy()`, find after the docker compose command:

```java
var composeResult = sshService.execute(machine, composeCmd);
appendLog(deployment, composeResult.getStdout(), LogLevel.INFO);
if (composeResult.getExitCode() != 0) {
    appendLog(deployment, "docker compose failed: " + composeResult.getStderr(), LogLevel.ERROR);
    fail(deployment);
    return;
}
```

Add immediately after (before the tunnel section):

```java
var psResult = sshService.execute(machine, "cd " + baseDir + " && docker compose ps 2>&1");
appendLog(deployment, "--- Container status ---\n" + psResult.getStdout(), LogLevel.INFO);
```

- [ ] **Step 3: Commit**

```bash
git add backend/src/main/java/com/automationcenter/service/DeploymentService.java
git commit -m "feat(deployment): log container status after compose deploy"
```

---

## Task 4: Frontend — webhook URL field in deployment wizard

**Files:**
- Modify: `frontend/src/types/index.ts`
- Modify: `frontend/src/pages/Deployments.tsx`

- [ ] **Step 1: Add webhookUrl to Deployment type**

Open `frontend/src/types/index.ts`. Find the `Deployment` interface. Add:

```typescript
webhookUrl?: string
```

- [ ] **Step 2: Add webhook URL input to the creation wizard**

Open `frontend/src/pages/Deployments.tsx`. Find the creation wizard form (the section with `repositoryUrl`, `branch`, etc.). Add an optional webhook URL input at the end of the form, before the submit button:

```tsx
<div className="space-y-1">
  <label className="text-xs font-medium opacity-60">Webhook URL (optional)</label>
  <input
    className="input-field"
    placeholder="https://your-service.com/hooks/deploy"
    value={form.webhookUrl ?? ''}
    onChange={e => setForm(f => ({ ...f, webhookUrl: e.target.value || undefined }))}
  />
  <p className="text-[11px] opacity-40">Called via HTTP POST on deployment success</p>
</div>
```

Make sure `form` state includes `webhookUrl?: string` and it's passed in the `createDeployment` call payload.

- [ ] **Step 3: Show webhook URL on deployment card (read-only)**

In the deployment card/detail section, find where `tunnelUrl` or `repositoryUrl` is shown. Add:

```tsx
{run.webhookUrl && (
  <div className="flex items-center gap-1.5 text-[11px] opacity-50 truncate">
    <span className="font-mono">{run.webhookUrl}</span>
  </div>
)}
```

- [ ] **Step 4: TypeScript check**

```bash
cd frontend && npx tsc --noEmit 2>&1 | head -30
```

Fix any errors.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/types/index.ts
git add frontend/src/pages/Deployments.tsx
git commit -m "feat(deployments): add webhook URL field to creation wizard"
```

---

## Self-Review

**Spec coverage:**
- [x] Health check — Task 3 (`docker compose ps` logged after both compose deploy paths)
- [x] Post-deploy webhooks — Task 2 (real HTTP POST), Task 1 (entity field), Task 4 (UI input)

**Placeholder scan:** No TBDs. All code shown in full.

**Type consistency:**
- `webhookUrl` field name used consistently across `Deployment.java`, `DeploymentRequest.java`, `DeploymentResponse.java`, `types/index.ts`
- `deploymentIdStr.trim()` before `Long.parseLong` handles any whitespace from raw bytes

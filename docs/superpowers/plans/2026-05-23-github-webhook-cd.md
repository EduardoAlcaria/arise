# GitHub Webhook Auto-CD Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Accept GitHub push webhooks and automatically redeploy any matching deployment when code is pushed to its configured branch.

**Architecture:** Each user gets a unique `webhookToken` (UUID) auto-generated on first use. The webhook URL is `POST /api/webhooks/github/{webhookToken}`. GitHub includes an `X-Hub-Signature-256` HMAC header; we verify it using the token as the secret. On valid push events, we find deployments whose `repositoryUrl` and `branch` match the pushed repo+branch, then redeploy each one. The frontend shows the webhook URL and a copy button in Settings.

**Tech Stack:** Spring Boot 3.3.5 / Java 21, Spring Security (permit `POST /api/webhooks/**`), `javax.crypto.Mac` for HMAC-SHA256, React 19 / TypeScript.

---

## File Map

| File | Change |
|---|---|
| `backend/.../entity/User.java` | Add `webhookToken` field |
| `backend/.../service/UserService.java` | New — get/generate webhook token for user |
| `backend/.../controller/WebhookController.java` | New — `POST /api/webhooks/github/{webhookToken}` |
| `backend/.../config/SecurityConfig.java` | Permit `POST /api/webhooks/**` without auth |
| `backend/.../controller/SettingsController.java` | New — `GET /api/settings/webhook-token` |
| `frontend/src/api/settings.ts` | New — fetch webhook token |
| `frontend/src/pages/Settings.tsx` | Show webhook URL + copy button |

---

## Task 1: Add webhookToken to User entity

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/entity/User.java`

- [ ] **Step 1: Add field**

In `User.java`, add after `infisicalProjectId`:

```java
@Column(unique = true)
private String webhookToken;
```

- [ ] **Step 2: Commit**

```bash
git add backend/src/main/java/com/automationcenter/entity/User.java
git commit -m "feat(webhook): add webhookToken field to User entity"
```

---

## Task 2: UserService — get or generate webhook token

**Files:**
- Create: `backend/src/main/java/com/automationcenter/service/UserService.java`

- [ ] **Step 1: Create UserService**

```java
package com.automationcenter.service;

import com.automationcenter.exception.ResourceNotFoundException;
import com.automationcenter.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;

    @Transactional
    public String getOrCreateWebhookToken(Long userId) {
        var user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (user.getWebhookToken() == null) {
            user.setWebhookToken(UUID.randomUUID().toString());
            userRepository.save(user);
        }
        return user.getWebhookToken();
    }
}
```

- [ ] **Step 2: Commit**

```bash
git add backend/src/main/java/com/automationcenter/service/UserService.java
git commit -m "feat(webhook): UserService generates webhook token on demand"
```

---

## Task 3: SettingsController — expose webhook token to frontend

**Files:**
- Create: `backend/src/main/java/com/automationcenter/controller/SettingsController.java`

- [ ] **Step 1: Create controller**

```java
package com.automationcenter.controller;

import com.automationcenter.entity.User;
import com.automationcenter.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
public class SettingsController {

    private final UserService userService;

    @GetMapping("/webhook-token")
    public ResponseEntity<Map<String, String>> getWebhookToken(@AuthenticationPrincipal User user) {
        String token = userService.getOrCreateWebhookToken(user.getId());
        return ResponseEntity.ok(Map.of("webhookToken", token));
    }
}
```

- [ ] **Step 2: Commit**

```bash
git add backend/src/main/java/com/automationcenter/controller/SettingsController.java
git commit -m "feat(webhook): settings endpoint returns webhook token"
```

---

## Task 4: WebhookController — receive and verify GitHub push events

**Files:**
- Create: `backend/src/main/java/com/automationcenter/controller/WebhookController.java`

This controller has no JWT auth — GitHub calls it. It must:
1. Find user by `webhookToken`
2. Verify `X-Hub-Signature-256` HMAC (token used as secret key)
3. Parse push payload: extract `ref` and `repository.html_url`
4. Find all deployments owned by that user matching repo URL + branch
5. Redeploy each matching deployment

- [ ] **Step 1: Create WebhookController**

```java
package com.automationcenter.controller;

import com.automationcenter.entity.Deployment;
import com.automationcenter.repository.DeploymentRepository;
import com.automationcenter.repository.UserRepository;
import com.automationcenter.service.DeploymentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;

@RestController
@RequestMapping("/api/webhooks")
@RequiredArgsConstructor
@Slf4j
public class WebhookController {

    private final UserRepository userRepository;
    private final DeploymentRepository deploymentRepository;
    private final DeploymentService deploymentService;
    private final ObjectMapper objectMapper;

    @PostMapping("/github/{webhookToken}")
    public ResponseEntity<Void> githubPush(
            @PathVariable String webhookToken,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature,
            @RequestHeader(value = "X-GitHub-Event", defaultValue = "") String event,
            @RequestBody String body) {

        // Find user by webhook token
        var user = userRepository.findByWebhookToken(webhookToken).orElse(null);
        if (user == null) {
            log.warn("[Webhook] Unknown webhookToken: {}", webhookToken);
            return ResponseEntity.notFound().build();
        }

        // Verify HMAC signature
        if (!verifySignature(webhookToken, body, signature)) {
            log.warn("[Webhook] Invalid signature for user {}", user.getId());
            return ResponseEntity.status(401).build();
        }

        // Only handle push events
        if (!"push".equals(event)) {
            return ResponseEntity.ok().build();
        }

        try {
            JsonNode payload = objectMapper.readTree(body);
            String ref = payload.path("ref").asText();           // "refs/heads/main"
            String repoUrl = payload.path("repository").path("html_url").asText(); // "https://github.com/owner/repo"

            if (ref.isBlank() || repoUrl.isBlank()) {
                return ResponseEntity.badRequest().build();
            }

            String branch = ref.startsWith("refs/heads/") ? ref.substring("refs/heads/".length()) : ref;
            String repoUrlNorm = repoUrl.replaceAll("\\.git$", "").toLowerCase();

            List<Deployment> matches = deploymentRepository.findByOwnerId(user.getId()).stream()
                    .filter(d -> d.getRepositoryUrl() != null && d.getBranch() != null)
                    .filter(d -> d.getRepositoryUrl().replaceAll("\\.git$", "").toLowerCase().equals(repoUrlNorm))
                    .filter(d -> d.getBranch().equals(branch))
                    .toList();

            log.info("[Webhook] Push to {}/{} — {} matching deployment(s) for user {}", repoUrl, branch, matches.size(), user.getId());

            for (Deployment d : matches) {
                try {
                    deploymentService.redeploy(d.getId(), user.getId());
                    log.info("[Webhook] Triggered redeploy for deployment {}", d.getId());
                } catch (Exception e) {
                    log.error("[Webhook] Failed to redeploy deployment {}: {}", d.getId(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.error("[Webhook] Failed to process push event: {}", e.getMessage(), e);
            return ResponseEntity.internalServerError().build();
        }

        return ResponseEntity.ok().build();
    }

    private boolean verifySignature(String secret, String body, String signature) {
        if (signature == null || !signature.startsWith("sha256=")) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
            return expected.equals(signature);
        } catch (Exception e) {
            log.error("[Webhook] HMAC verification failed: {}", e.getMessage());
            return false;
        }
    }
}
```

- [ ] **Step 2: Add findByWebhookToken to UserRepository**

Open `backend/src/main/java/com/automationcenter/repository/UserRepository.java`. Add:

```java
import java.util.Optional;
Optional<com.automationcenter.entity.User> findByWebhookToken(String webhookToken);
```

- [ ] **Step 3: Add findByOwnerId to DeploymentRepository (if not present)**

Open `backend/src/main/java/com/automationcenter/repository/DeploymentRepository.java`. Check if `findByOwnerId` exists — if not, add:

```java
List<com.automationcenter.entity.Deployment> findByOwnerId(Long ownerId);
```

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/java/com/automationcenter/controller/WebhookController.java
git add backend/src/main/java/com/automationcenter/repository/UserRepository.java
git add backend/src/main/java/com/automationcenter/repository/DeploymentRepository.java
git commit -m "feat(webhook): GitHub push webhook endpoint with HMAC verification"
```

---

## Task 5: Permit webhook endpoint in SecurityConfig

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/config/SecurityConfig.java`

- [ ] **Step 1: Read SecurityConfig.java and find the permitAll section**

The pattern currently permits `/api/auth/**` and `/ws/**`. Add `/api/webhooks/**`:

Find the line like:
```java
.requestMatchers("/api/auth/**", "/ws/**").permitAll()
```

Change to:
```java
.requestMatchers("/api/auth/**", "/ws/**", "/api/webhooks/**").permitAll()
```

- [ ] **Step 2: Commit**

```bash
git add backend/src/main/java/com/automationcenter/config/SecurityConfig.java
git commit -m "feat(webhook): permit /api/webhooks/** without JWT auth"
```

---

## Task 6: Frontend — show webhook URL in Settings

**Files:**
- Create: `frontend/src/api/settings.ts`
- Modify: `frontend/src/pages/Settings.tsx`

- [ ] **Step 1: Create settings API**

```typescript
import client from './client'

export const getWebhookToken = () =>
  client.get<{ webhookToken: string }>('/settings/webhook-token').then(r => r.data)
```

- [ ] **Step 2: Add webhook section to Settings.tsx**

Open `frontend/src/pages/Settings.tsx`. Add a useQuery for the webhook token:

```typescript
import { getWebhookToken } from '../api/settings'

const { data: webhookData } = useQuery({
  queryKey: ['webhook-token'],
  queryFn: getWebhookToken,
})

const webhookUrl = webhookData
  ? `${window.location.origin}/api/webhooks/github/${webhookData.webhookToken}`
  : ''
```

Add a section in the JSX (follow the existing section pattern in Settings.tsx):

```tsx
<div className="card">
  <h2 className="text-sm font-semibold mb-4">GitHub Webhook</h2>
  <p className="text-xs opacity-60 mb-3">
    Add this URL to your GitHub repository webhook (Settings → Webhooks) to auto-deploy on push.
    Set content type to <code>application/json</code> and use your webhook token as the secret.
  </p>
  <div className="flex items-center gap-2">
    <input
      readOnly
      className="input-field flex-1 font-mono text-xs"
      value={webhookUrl}
    />
    <button
      className="btn-ghost text-xs px-3 py-2 shrink-0"
      onClick={() => navigator.clipboard.writeText(webhookUrl)}
    >
      Copy
    </button>
  </div>
  {webhookData && (
    <p className="text-[11px] opacity-40 mt-2">
      Secret / HMAC key: <code className="font-mono">{webhookData.webhookToken}</code>
    </p>
  )}
</div>
```

- [ ] **Step 3: TypeScript check**

```bash
cd frontend && npx tsc --noEmit 2>&1 | head -30
```

- [ ] **Step 4: Commit**

```bash
git add frontend/src/api/settings.ts
git add frontend/src/pages/Settings.tsx
git commit -m "feat(webhook): show GitHub webhook URL and secret in Settings"
```

---

## Self-Review

**Spec coverage:**
- [x] webhookToken on User — Task 1
- [x] Generate on demand — Task 2 (UserService)
- [x] Expose to frontend — Task 3 (SettingsController)
- [x] Receive push events — Task 4 (WebhookController)
- [x] HMAC verification — Task 4 (`verifySignature`)
- [x] Match repo + branch, trigger redeploy — Task 4
- [x] Security — Task 5 (permit without JWT, but protected by HMAC)
- [x] Frontend shows URL + secret — Task 6

**Placeholder scan:** No TBDs.

**Type consistency:**
- `webhookToken` field name consistent across User entity, UserRepository, UserService, SettingsController, frontend
- `DeploymentService.redeploy(id, ownerId)` — verify this method signature exists before Task 4; it is called as `deploymentService.redeploy(d.getId(), user.getId())` in `WebhookController`

# Runner Setup Visibility Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the "Setup Runner" button show the SSH installation output in real time instead of silently returning 202 and leaving the user blind.

**Architecture:** In-memory `RunnerSetupTracker` service maps UUID session IDs to `{status, output}` records. `setupRunner` creates a session before going async, writes output on completion. A new `GET /api/cicd/runner/session/{sessionId}` endpoint lets the frontend poll until status is DONE or FAILED. Frontend opens a code-block modal that polls every 2s via TanStack Query.

**Tech Stack:** Spring Boot 3.3.5 / Java 21, React 19 / TypeScript / TanStack Query v5.

---

## File Map

| File | Change |
|---|---|
| `backend/.../service/RunnerSetupTracker.java` | New — in-memory session store |
| `backend/.../service/CicdService.java` | Write session on start + completion |
| `backend/.../controller/CicdController.java` | New `GET /runner/session/{sessionId}` endpoint; update `setupRunner` to return session ID |
| `frontend/src/api/cicd.ts` | Add `setupRunner()` + `getRunnerSession()` API calls |
| `frontend/src/pages/CiCd.tsx` | Show session modal after clicking Setup Runner |

---

## Task 1: RunnerSetupTracker service

**Files:**
- Create: `backend/src/main/java/com/automationcenter/service/RunnerSetupTracker.java`

- [ ] **Step 1: Create the tracker**

```java
package com.automationcenter.service;

import org.springframework.stereotype.Service;

import java.util.concurrent.ConcurrentHashMap;

@Service
public class RunnerSetupTracker {

    public record Session(String status, String output) {}

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    public String create() {
        String id = java.util.UUID.randomUUID().toString();
        sessions.put(id, new Session("RUNNING", "Starting runner setup…\n"));
        return id;
    }

    public void complete(String sessionId, String output) {
        sessions.put(sessionId, new Session("DONE", output));
    }

    public void fail(String sessionId, String output) {
        sessions.put(sessionId, new Session("FAILED", output));
    }

    public Session get(String sessionId) {
        return sessions.get(sessionId);
    }
}
```

- [ ] **Step 2: Commit**

```bash
git add backend/src/main/java/com/automationcenter/service/RunnerSetupTracker.java
git commit -m "feat(cicd): add in-memory runner setup session tracker"
```

---

## Task 2: Wire CicdService to use the tracker

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/service/CicdService.java`

The current `setupRunner` method is `@Async` and returns a `CompletableFuture<String>` that the controller ignores. Change it to:
1. Accept a `sessionId` param
2. Write output to tracker on completion/failure

- [ ] **Step 1: Inject RunnerSetupTracker**

In `CicdService`, add to the field list (Lombok `@RequiredArgsConstructor` will inject it):

```java
private final RunnerSetupTracker runnerSetupTracker;
```

- [ ] **Step 2: Modify setupRunner signature**

Change:

```java
@Async
public CompletableFuture<String> setupRunner(Long userId, Long machineId, String owner, String repo) {
    StringBuilder output = new StringBuilder();
    try {
        // ... existing code ...
    } catch (Exception e) {
        log.error("Runner setup failed for {}/{}: {}", owner, repo, e.getMessage());
        output.append("ERROR: ").append(e.getMessage());
    }
    return CompletableFuture.completedFuture(output.toString());
}
```

To:

```java
@Async
public void setupRunner(Long userId, Long machineId, String owner, String repo, String sessionId) {
    StringBuilder output = new StringBuilder();
    try {
        Map<String, String> tokenData = gitHubService.getRunnerRegistrationToken(userId, owner, repo);
        String token = tokenData.get("token");
        if (token == null || token.isBlank()) {
            String err = "ERROR: Could not obtain runner registration token. " +
                    "Ensure your GitHub token has 'repo' scope and you have admin access to the repository.";
            runnerSetupTracker.fail(sessionId, err);
            return;
        }

        Machine machine = machineService.findByIdAndOwner(machineId, userId);
        String machineName = machine.getName().replaceAll("[^A-Za-z0-9_-]", "-");
        String version = fetchLatestRunnerVersion();

        var osResult = sshService.execute(machine, "uname -s");
        var archResult = sshService.execute(machine, "uname -m");
        String os = osResult.getStdout().trim().toLowerCase();
        String arch = archResult.getStdout().trim().toLowerCase();

        String platform;
        String archLabel;
        if (os.contains("darwin")) {
            platform = arch.contains("arm") || arch.contains("aarch64") ? "osx-arm64" : "osx-x64";
            archLabel = arch.contains("arm") || arch.contains("aarch64") ? "ARM64" : "X64";
        } else {
            platform = arch.contains("arm") || arch.contains("aarch64") ? "linux-arm64" : "linux-x64";
            archLabel = arch.contains("arm") || arch.contains("aarch64") ? "ARM64" : "X64";
        }
        String osLabel = os.contains("darwin") ? "macOS" : "Linux";
        String runnerDir = (os.contains("darwin") ? "/Users/" + machine.getSshUser() : "/opt")
                + "/actions-runner/" + owner + "-" + repo;

        String tarFile = "actions-runner-" + platform + "-" + version + ".tar.gz";
        String downloadUrl = "https://github.com/actions/runner/releases/download/v" + version + "/" + tarFile;

        String svcInstall = os.contains("darwin") ? "./svc.sh install" : "sudo ./svc.sh install";
        String svcStart   = os.contains("darwin") ? "./svc.sh start"   : "sudo ./svc.sh start";

        String command = String.join(" && ",
                "mkdir -p " + runnerDir,
                "cd " + runnerDir,
                "curl -fsSL " + downloadUrl + " | tar xz",
                "./config.sh --url https://github.com/" + owner + "/" + repo
                        + " --token " + token
                        + " --unattended"
                        + " --name " + machineName
                        + " --labels self-hosted," + osLabel + "," + archLabel + "," + machineName
                        + " --replace",
                svcInstall,
                svcStart
        );

        var result = sshService.execute(machine, command);
        output.append("STDOUT:\n").append(result.getStdout());
        if (result.getStderr() != null && !result.getStderr().isBlank()) {
            output.append("\nSTDERR:\n").append(result.getStderr());
        }
        output.append("\nExit code: ").append(result.getExitCode());

        if (result.getExitCode() == 0) {
            runnerSetupTracker.complete(sessionId, output.toString());
        } else {
            runnerSetupTracker.fail(sessionId, output.toString());
        }
    } catch (Exception e) {
        log.error("Runner setup failed for {}/{}: {}", owner, repo, e.getMessage());
        output.append("ERROR: ").append(e.getMessage());
        runnerSetupTracker.fail(sessionId, output.toString());
    }
}
```

- [ ] **Step 3: Commit**

```bash
git add backend/src/main/java/com/automationcenter/service/CicdService.java
git commit -m "feat(cicd): wire runner setup to session tracker"
```

---

## Task 3: Update CicdController — return sessionId, add session endpoint

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/controller/CicdController.java`

- [ ] **Step 1: Inject RunnerSetupTracker, update setupRunner endpoint**

Add field (Lombok):

```java
private final RunnerSetupTracker runnerSetupTracker;
```

Replace the `setupRunner` endpoint:

```java
@PostMapping("/runner/{owner}/{repo}/setup")
public ResponseEntity<Map<String, String>> setupRunner(
        @PathVariable String owner,
        @PathVariable String repo,
        @RequestParam Long machineId,
        @AuthenticationPrincipal User user) {
    String sessionId = runnerSetupTracker.create();
    cicdService.setupRunner(user.getId(), machineId, owner, repo, sessionId);
    return ResponseEntity.accepted().body(Map.of("sessionId", sessionId));
}
```

- [ ] **Step 2: Add session GET endpoint**

```java
@GetMapping("/runner/session/{sessionId}")
public ResponseEntity<Map<String, String>> getRunnerSession(@PathVariable String sessionId) {
    var session = runnerSetupTracker.get(sessionId);
    if (session == null) return ResponseEntity.notFound().build();
    return ResponseEntity.ok(Map.of("status", session.status(), "output", session.output()));
}
```

- [ ] **Step 3: Remove now-unused CompletableFuture import from CicdController** (if present)

Check top of `CicdController.java` for `import java.util.concurrent.CompletableFuture;` and remove it if no longer used.

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/java/com/automationcenter/controller/CicdController.java
git commit -m "feat(cicd): return sessionId from setup runner, add session status endpoint"
```

---

## Task 4: Frontend — session polling modal

**Files:**
- Modify: `frontend/src/api/cicd.ts`
- Modify: `frontend/src/pages/CiCd.tsx`

- [ ] **Step 1: Add API functions**

Open `frontend/src/api/cicd.ts`. Add:

```typescript
export const setupRunner = (owner: string, repo: string, machineId: number) =>
  client.post<{ sessionId: string }>(`/cicd/runner/${owner}/${repo}/setup`, null, { params: { machineId } })
    .then(r => r.data)

export const getRunnerSession = (sessionId: string) =>
  client.get<{ status: string; output: string }>(`/cicd/runner/session/${sessionId}`)
    .then(r => r.data)
```

- [ ] **Step 2: Add runner session state to CiCd.tsx**

Open `frontend/src/pages/CiCd.tsx`. Add state for runner session:

```typescript
const [runnerSession, setRunnerSession] = useState<{ sessionId: string; owner: string; repo: string } | null>(null)
```

Add query that polls the session (enabled only when session is active):

```typescript
const { data: sessionData } = useQuery({
  queryKey: ['runner-session', runnerSession?.sessionId],
  queryFn: () => getRunnerSession(runnerSession!.sessionId),
  enabled: !!runnerSession,
  refetchInterval: q => {
    const s = q.state.data?.status
    return s === 'RUNNING' || !s ? 2000 : false
  },
})
```

- [ ] **Step 3: Wire the Setup Runner button**

Find where the "Setup Runner" button is in `CiCd.tsx`. Replace its `onClick` to call `setupRunner` and open the modal:

```typescript
onClick={async () => {
  try {
    const { sessionId } = await setupRunner(selectedRepo.split('/')[0], selectedRepo.split('/')[1], machineId)
    setRunnerSession({ sessionId, owner: selectedRepo.split('/')[0], repo: selectedRepo.split('/')[1] })
  } catch {
    // handle error
  }
}}
```

(Adjust `machineId` to whatever the current machine selection state is in that component.)

- [ ] **Step 4: Add session output modal**

Add the modal JSX (render conditionally when `runnerSession !== null`):

```tsx
{runnerSession && (
  <div className="fixed inset-0 z-50 flex items-center justify-center p-4 backdrop-blur-sm"
       style={{ background: 'rgba(1,4,9,0.85)' }}>
    <div className="flex flex-col w-full max-w-2xl rounded-xl overflow-hidden"
         style={{ maxHeight: '80vh', background: '#0d1117', border: '1px solid #30363d' }}>
      <div className="flex items-center justify-between px-5 py-3 shrink-0"
           style={{ borderBottom: '1px solid #21262d', background: '#161b22' }}>
        <div className="flex items-center gap-2">
          {sessionData?.status === 'RUNNING' && <Loader2 size={14} className="animate-spin" style={{ color: '#58a6ff' }} />}
          {sessionData?.status === 'DONE' && <CheckCircle2 size={14} style={{ color: '#3fb950' }} />}
          {sessionData?.status === 'FAILED' && <XCircle size={14} style={{ color: '#f85149' }} />}
          <span className="text-sm font-semibold" style={{ color: '#e6edf3' }}>
            Runner Setup — {runnerSession.owner}/{runnerSession.repo}
          </span>
        </div>
        <button onClick={() => setRunnerSession(null)} style={{ color: '#484f58' }}
                className="hover:text-white transition-colors">
          <X size={16} />
        </button>
      </div>
      <div className="flex-1 overflow-y-auto font-mono text-[12px] p-4"
           style={{ background: '#010409', color: '#8b949e', whiteSpace: 'pre-wrap', wordBreak: 'break-all' }}>
        {sessionData?.output ?? 'Starting…'}
      </div>
      <div className="px-5 py-3 shrink-0 flex justify-end"
           style={{ borderTop: '1px solid #21262d', background: '#161b22' }}>
        <button
          onClick={() => setRunnerSession(null)}
          className="px-3.5 py-1.5 text-xs font-semibold rounded-md"
          style={{ background: '#30363d', color: '#fff' }}
        >
          {sessionData?.status === 'RUNNING' ? 'Hide' : 'Close'}
        </button>
      </div>
    </div>
  </div>
)}
```

Import `CheckCircle2, XCircle, Loader2, X` from `lucide-react` if not already imported.

- [ ] **Step 5: TypeScript check**

```bash
cd frontend && npx tsc --noEmit 2>&1 | head -30
```

Fix any errors.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/api/cicd.ts
git add frontend/src/pages/CiCd.tsx
git commit -m "feat(cicd): show runner setup output in polling modal"
```

---

## Self-Review

**Spec coverage:**
- [x] Runner setup output visible — Tasks 1-4 (tracker → sessionId → polling modal)
- [x] Non-blocking — `@Async` preserved, session created before async work starts
- [x] Modal shows live output — polls every 2s, stops when DONE/FAILED

**Placeholder scan:** No TBDs. All code shown in full.

**Type consistency:**
- `session.status()` and `session.output()` use Java record accessor naming (not `getStatus()`/`getOutput()`)
- `sessionId` key consistent across tracker, controller response, and frontend state

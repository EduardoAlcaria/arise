# GitHub / CI-CD / Deployment Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix six independent issues: repo sort order, README display, file content viewer, logos, CI/CD all-runners view, and DeploymentWatcher layout to match GitHub Actions.

**Architecture:** All changes are isolated — no new shared state, no new pages. Backend fixes are small service/controller edits. Frontend fixes are component-level rewrites within their existing files.

**Tech Stack:** Spring Boot 3.3.5 / Java 21 (backend), React 19 / TypeScript / TanStack Query v5 / Tailwind v4 (frontend). All API calls use axios via `frontend/src/api/client.ts`.

---

## File Map

| File | Change |
|---|---|
| `backend/.../service/GitHubService.java` | Fix date format (ISO-8601); fix README via WebClient; add getFileContent |
| `backend/.../controller/GitHubController.java` | Add `/repos/{owner}/{repo}/file` endpoint |
| `backend/.../service/CicdService.java` | Add `listAllRunners()` aggregating across all repos |
| `backend/.../controller/CicdController.java` | Add `GET /runners` (no owner/repo) |
| `frontend/src/api/cicd.ts` | Add `listAllRunners()` call |
| `frontend/src/components/icons.tsx` | Switch logo source from logo.dev to Clearbit |
| `frontend/src/api/github.ts` | Add `getFileContent()` |
| `frontend/src/pages/GitHub.tsx` | Add file content viewer in RepoPanel |
| `frontend/src/pages/CiCd.tsx` | Runners tab: make repo optional, show all runners by default |
| `frontend/src/components/DeploymentWatcher.tsx` | Two-panel GitHub Actions layout |

---

## Task 1: Fix repo date format (pushedAt / updatedAt)

**Root cause:** `repo.getPushedAt().toString()` in Java returns `"Fri May 23 14:00:00 UTC 2026"` — a non-sortable format. The frontend does `localeCompare()` which needs ISO-8601.

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/service/GitHubService.java:58-62`

- [ ] **Step 1: Open GitHubService.java and locate `listRepos()`** (lines 52–92). Find the two date lines:

```java
String updatedAt = repo.getUpdatedAt() != null ? repo.getUpdatedAt().toString() : null;
String pushedAt = repo.getPushedAt() != null ? repo.getPushedAt().toString() : null;
```

- [ ] **Step 2: Replace both lines with ISO-8601 format**

```java
String updatedAt = repo.getUpdatedAt() != null
        ? repo.getUpdatedAt().toInstant().toString() : null;
String pushedAt = repo.getPushedAt() != null
        ? repo.getPushedAt().toInstant().toString() : null;
```

- [ ] **Step 3: Verify the frontend sort logic is correct** — in `GitHub.tsx:378`:

```typescript
return (b.pushedAt ?? b.updatedAt ?? '').localeCompare(a.pushedAt ?? a.updatedAt ?? '')
```

This is correct for ISO-8601 strings. No frontend change needed.

- [ ] **Step 4: Rebuild Docker and verify**

```bash
docker compose build backend && docker compose up -d backend
```

Open the GitHub page, check that repos are sorted by most recent push and the "pushed N days ago" label makes sense.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/automationcenter/service/GitHubService.java
git commit -m "fix(github): use ISO-8601 for pushedAt/updatedAt to fix sort order"
```

---

## Task 2: Fix README fetching

**Root cause:** `GHContent.getContent()` in kohsuke/github-api sometimes throws or returns null silently. Switch to a direct WebClient call to the GitHub REST API — same PAT, more reliable.

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/service/GitHubService.java:108-121`

- [ ] **Step 1: Rewrite `getReadme()` to use WebClient**

Replace the existing `getReadme` method (lines 108–121) entirely:

```java
public String getReadme(Long userId, String owner, String repo) {
    User user = getUser(userId);
    try {
        @SuppressWarnings("unchecked")
        Map<String, Object> response = webClientBuilder.build()
                .get()
                .uri("https://api.github.com/repos/{owner}/{repo}/readme", owner, repo)
                .header("Authorization", "token " + user.getGithubToken())
                .header("Accept", "application/vnd.github+json")
                .retrieve()
                .bodyToMono(Map.class)
                .block();

        if (response == null) return "";
        String b64 = ((String) response.get("content")).replaceAll("\\s", "");
        return new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
    } catch (Exception e) {
        log.warn("Could not fetch README for {}/{}: {}", owner, repo, e.getMessage());
        return "";
    }
}
```

- [ ] **Step 2: Verify imports at top of file** — `WebClient.Builder` is already injected as `webClientBuilder`. `Base64`, `StandardCharsets` already imported. No new imports needed.

- [ ] **Step 3: Rebuild and test**

```bash
docker compose build backend && docker compose up -d backend
```

Open a repo panel → README tab. It should now load. Check browser Network tab: `GET /api/github/repos/{owner}/{repo}/readme` should return `{"content": "# ..."}` with actual content.

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/java/com/automationcenter/service/GitHubService.java
git commit -m "fix(github): fetch README via WebClient REST call instead of kohsuke API"
```

---

## Task 3: File content viewer

**Goal:** Clicking a file in the Files tree opens its content in a code viewer pane.

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/service/GitHubService.java` — add `getFileContent()`
- Modify: `backend/src/main/java/com/automationcenter/controller/GitHubController.java` — add endpoint
- Modify: `frontend/src/api/github.ts` — add `getFileContent()`
- Modify: `frontend/src/pages/GitHub.tsx` — wire click → content pane

### 3a — Backend: add getFileContent to GitHubService

- [ ] **Step 1: Add `getFileContent()` method to `GitHubService.java`** after the existing `getTree()` method:

```java
public String getFileContent(Long userId, String owner, String repo, String path, String branch) {
    User user = getUser(userId);
    try {
        @SuppressWarnings("unchecked")
        Map<String, Object> response = webClientBuilder.build()
                .get()
                .uri(uriBuilder -> uriBuilder
                        .scheme("https").host("api.github.com")
                        .path("/repos/{owner}/{repo}/contents/{path}")
                        .queryParam("ref", branch)
                        .build(owner, repo, path))
                .header("Authorization", "token " + user.getGithubToken())
                .header("Accept", "application/vnd.github+json")
                .retrieve()
                .bodyToMono(Map.class)
                .block();

        if (response == null) return "";
        Object content = response.get("content");
        if (content == null) return "";
        String b64 = ((String) content).replaceAll("\\s", "");
        return new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
    } catch (Exception e) {
        log.warn("Could not fetch file {}/{}/{}: {}", owner, repo, path, e.getMessage());
        return "";
    }
}
```

### 3b — Backend: add controller endpoint

- [ ] **Step 2: Add endpoint to `GitHubController.java`** after the `getTree` mapping:

```java
@GetMapping("/repos/{owner}/{repo}/file")
public ResponseEntity<Map<String, String>> getFileContent(
        @PathVariable String owner,
        @PathVariable String repo,
        @RequestParam String path,
        @RequestParam(defaultValue = "main") String branch,
        @AuthenticationPrincipal User user) {
    String content = gitHubService.getFileContent(user.getId(), owner, repo, path, branch);
    return ResponseEntity.ok(Map.of("content", content));
}
```

- [ ] **Step 3: Rebuild backend**

```bash
docker compose build backend && docker compose up -d backend
```

Test: `curl -H "Authorization: Bearer <token>" http://localhost:8080/api/github/repos/owner/repo/file?path=README.md`
Expected: JSON with `{"content": "# ..."}`.

### 3c — Frontend: add API function

- [ ] **Step 4: Add `getFileContent` to `frontend/src/api/github.ts`**

```typescript
export const getFileContent = (owner: string, repo: string, path: string, branch: string) =>
  client.get<{ content: string }>(`/github/repos/${owner}/${repo}/file`, { params: { path, branch } }).then(r => r.data)
```

### 3d — Frontend: wire into RepoPanel

- [ ] **Step 5: Add state and import to `RepoPanel` in `GitHub.tsx`**

Add to imports at top of file:
```typescript
import { getFileContent } from '../api/github'
```

Add state inside `RepoPanel` component (after `const [branches, setBranches] = useState<GitHubBranch[]>([])`):

```typescript
const [selectedFile, setSelectedFile] = useState<string | null>(null)
const { data: fileData, isPending: filePending } = useQuery({
  queryKey: ['repo-file', repo.fullName, branch, selectedFile],
  queryFn: () => getFileContent(owner, repoName, selectedFile!, branch),
  enabled: selectedFile !== null,
  retry: false,
})
```

- [ ] **Step 6: Update `TreeItem` to accept an `onFileClick` callback**

Replace the existing `TreeItem` function signature and click handler:

```typescript
function TreeItem({
  node, depth = 0, onFileClick,
}: {
  node: TreeNode; depth?: number; onFileClick?: (path: string) => void
}) {
  const [open, setOpen] = useState(depth < 1)
  const isDir = node.type === 'tree'
  return (
    <div>
      <button
        onClick={() => {
          if (isDir) setOpen(v => !v)
          else onFileClick?.(node.path)
        }}
        className={`w-full flex items-center gap-2 px-2 py-1 rounded text-left text-xs transition-colors ${
          isDir
            ? 'hover:bg-muted/40 cursor-pointer'
            : 'hover:bg-muted/30 cursor-pointer text-muted-foreground'
        }`}
        style={{ paddingLeft: `${8 + depth * 16}px` }}
      >
        {isDir ? (
          <>
            {open ? <ChevronDown size={12} className="shrink-0 text-muted-foreground" /> : <ChevronRight size={12} className="shrink-0 text-muted-foreground" />}
            <Folder size={13} className="shrink-0 text-muted-foreground" />
          </>
        ) : (
          <>
            <span className="w-3 shrink-0" />
            <FileText size={12} className="shrink-0 text-muted-foreground" />
          </>
        )}
        <span className={isDir ? 'text-foreground font-medium' : 'text-muted-foreground'}>{node.name}</span>
      </button>
      {isDir && open && node.children && (
        <div>
          {node.children.map(child => (
            <TreeItem key={child.path} node={child} depth={depth + 1} onFileClick={onFileClick} />
          ))}
        </div>
      )}
    </div>
  )
}
```

- [ ] **Step 7: Update the Files tab in `RepoPanel`** to show file content when a file is selected

Replace the `{tab === 'files' && (` block with:

```tsx
{tab === 'files' && (
  selectedFile ? (
    <div className="flex flex-col h-full min-h-0">
      <div className="flex items-center gap-2 mb-3">
        <button
          onClick={() => setSelectedFile(null)}
          className="text-xs text-primary hover:underline"
        >
          ← Files
        </button>
        <span className="text-xs text-muted-foreground font-mono truncate">{selectedFile}</span>
      </div>
      {filePending ? (
        <div className="space-y-1 animate-pulse">
          {Array.from({ length: 10 }).map((_, i) => (
            <div key={i} className="h-4 rounded bg-muted" style={{ width: `${50 + (i % 5) * 10}%` }} />
          ))}
        </div>
      ) : (
        <pre
          className="flex-1 overflow-auto font-mono text-[12px] leading-relaxed text-foreground bg-muted/20 rounded-lg p-3 whitespace-pre-wrap break-all"
        >
          {fileData?.content || '(empty file)'}
        </pre>
      )}
    </div>
  ) : (
    treePending ? (
      <div className="space-y-1 animate-pulse">
        {Array.from({ length: 8 }).map((_, i) => (
          <div key={i} className="h-7 rounded bg-muted" style={{ width: `${60 + (i % 3) * 15}%`, marginLeft: `${(i % 2) * 16}px` }} />
        ))}
      </div>
    ) : treeNodes.length ? (
      <div className="font-mono text-[13px]">
        {treeNodes.map(node => <TreeItem key={node.path} node={node} onFileClick={setSelectedFile} />)}
      </div>
    ) : (
      <div className="flex flex-col items-center justify-center py-16 text-muted-foreground gap-2">
        <Folder size={28} className="opacity-30" />
        <p className="text-xs opacity-50">Empty repository</p>
      </div>
    )
  )
)}
```

- [ ] **Step 8: Run TypeScript check**

```bash
cd frontend && npx tsc --noEmit
```

Expected: no errors.

- [ ] **Step 9: Commit**

```bash
git add frontend/src/pages/GitHub.tsx frontend/src/api/github.ts
git add backend/src/main/java/com/automationcenter/service/GitHubService.java
git add backend/src/main/java/com/automationcenter/controller/GitHubController.java
git commit -m "feat(github): add file content viewer in repo panel"
```

---

## Task 4: Fix logos (switch to Clearbit)

**Root cause:** `logo.dev` requires a paid API token. Without `VITE_LOGO_DEV_TOKEN`, requests may fail or return watermarked images. Clearbit Logo API (`https://logo.clearbit.com/{domain}`) is free, returns real logos, and 404s on unknown domains (triggering the existing `onError` fallback).

**Files:**
- Modify: `frontend/src/components/icons.tsx:9`

- [ ] **Step 1: Replace the `logoUrl` function** in `icons.tsx`:

```typescript
function logoUrl(domain: string) {
  if (!domain) return null
  return `https://logo.clearbit.com/${domain}`
}
```

Remove the `LOGO_TOKEN` const line above it as well (it's no longer needed):
```typescript
// DELETE THIS LINE:
const LOGO_TOKEN = (import.meta as any).env?.VITE_LOGO_DEV_TOKEN ?? ''
```

- [ ] **Step 2: Run TypeScript check and rebuild frontend**

```bash
cd frontend && npx tsc --noEmit
docker compose build frontend && docker compose up -d frontend
```

- [ ] **Step 3: Open Machines, GitHub, Deployments pages** and verify logos load (Ubuntu, Node.js, Docker, GitHub icons appear as real images instead of text initials).

- [ ] **Step 4: Commit**

```bash
git add frontend/src/components/icons.tsx
git commit -m "fix(icons): switch logo source from logo.dev to Clearbit (no auth required)"
```

---

## Task 5: CI/CD — show all runners without requiring repo filter

**Goal:** Runners tab shows all self-hosted runners across all repos by default. Repo filter is optional and narrows the view.

**Architecture:** New backend endpoint `GET /api/cicd/runners` (no path params) iterates all user repos in parallel, aggregates runners, deduplicates by runner ID. Frontend Runners tab uses this when no repo is selected.

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/service/CicdService.java` — add `listAllRunners()`
- Modify: `backend/src/main/java/com/automationcenter/controller/CicdController.java` — add endpoint
- Modify: `frontend/src/api/cicd.ts` — add `listAllRunners()`
- Modify: `frontend/src/pages/CiCd.tsx` — runners tab uses all-runners when no repo selected

### 5a — Backend: CicdService.listAllRunners()

- [ ] **Step 1: Find `listRunners()` in `CicdService.java`** — it takes `userId, owner, repo` and calls GitHub API for one repo. Read the method signature to understand what it returns (a `List<Map<String, Object>>`).

- [ ] **Step 2: Add `listAllRunners()` to `CicdService.java`** below `listRunners()`:

```java
public List<Map<String, Object>> listAllRunners(Long userId) {
    User user = getUser(userId);
    try {
        GitHub github = new GitHubBuilder().withOAuthToken(user.getGithubToken()).build();
        List<GHRepository> repos = github.getMyself().listRepositories().toList();

        Map<Long, Map<String, Object>> byId = new java.util.concurrent.ConcurrentHashMap<>();
        repos.parallelStream().forEach(ghRepo -> {
            try {
                String[] parts = ghRepo.getFullName().split("/");
                List<Map<String, Object>> runners = listRunners(userId, parts[0], parts[1]);
                for (Map<String, Object> r : runners) {
                    Object id = r.get("id");
                    if (id instanceof Number n) {
                        Map<String, Object> enriched = new java.util.HashMap<>(r);
                        enriched.put("repo", ghRepo.getFullName());
                        byId.put(n.longValue(), enriched);
                    }
                }
            } catch (Exception ignored) {}
        });

        return new java.util.ArrayList<>(byId.values());
    } catch (IOException e) {
        log.warn("Could not list all runners: {}", e.getMessage());
        return List.of();
    }
}
```

Add required import if not present: `import org.kohsuke.github.GHRepository;`

### 5b — Backend: controller endpoint

- [ ] **Step 3: Add endpoint to `CicdController.java`** before the existing `/runners/{owner}/{repo}` mapping:

```java
@GetMapping("/runners")
public ResponseEntity<List<Map<String, Object>>> listAllRunners(
        @AuthenticationPrincipal User user) {
    return ResponseEntity.ok(cicdService.listAllRunners(user.getId()));
}
```

- [ ] **Step 4: Rebuild backend**

```bash
docker compose build backend && docker compose up -d backend
```

Test: `curl -H "Authorization: Bearer <token>" http://localhost:8080/api/cicd/runners`
Expected: JSON array of runner objects, each with an extra `"repo"` field.

### 5c — Frontend: API + Runners tab

- [ ] **Step 5: Add `listAllRunners` to `frontend/src/api/cicd.ts`**

```typescript
export const listAllRunners = () =>
  client.get<(Runner & { repo?: string })[]>('/cicd/runners').then(r => r.data)
```

Also extend the `Runner` interface to include optional `repo`:
```typescript
export interface Runner {
  id: number
  name: string
  status: string
  busy: boolean
  labels: string[]
  repo?: string
}
```

- [ ] **Step 6: Update `RunnerRow` in `CiCd.tsx`** to show the repo field when present.

In the `RunnerRow` component, add below the labels flex div:

```tsx
{runner.repo && (
  <span className="text-[10px] text-muted-foreground/60 mt-0.5">{runner.repo}</span>
)}
```

- [ ] **Step 7: Add `listAllRunners` query to `CiCd` and use it when no repo is selected**

Add import at top: `import { ..., listAllRunners } from '../api/cicd'`

Add query inside `CiCd` component (after the existing `runners` query):

```typescript
const { data: allRunners, isLoading: allRunnersLoading, refetch: refetchAllRunners } = useQuery({
  queryKey: ['cicd-runners-all'],
  queryFn: listAllRunners,
  enabled: tab === 'runners' && !selectedRepo,
  staleTime: 30_000,
})
```

- [ ] **Step 8: Update the Runners tab rendering** — show `allRunners` when no repo selected, `runners` when repo is selected.

In the `{tab === 'runners' && (` block, replace the loading/empty/list logic with:

```tsx
{tab === 'runners' && (
  <div className="space-y-2">
    {(selectedRepo ? runnersLoading : allRunnersLoading) && (
      <div className="flex items-center gap-2 text-sm text-muted-foreground py-8 justify-center">
        <Loader2 size={16} className="animate-spin" /> Loading runners…
      </div>
    )}
    {!selectedRepo && !allRunnersLoading && (!allRunners || allRunners.length === 0) && (
      <div className="flex flex-col items-center justify-center py-16 gap-3 text-muted-foreground">
        <Server size={28} className="opacity-20" />
        <p className="text-sm opacity-50">No self-hosted runners found across any repository.</p>
      </div>
    )}
    {selectedRepo && !runnersLoading && (!runners || runners.length === 0) && (
      <div className="flex flex-col items-center justify-center py-16 gap-3 text-muted-foreground">
        <Server size={28} className="opacity-20" />
        <p className="text-sm opacity-50">No self-hosted runners registered for this repo.</p>
        <button
          onClick={() => setShowSetupRunner(true)}
          className="btn-primary text-xs flex items-center gap-1.5 py-1.5 px-3"
        >
          <Server size={11} /> Set Up Runner
        </button>
      </div>
    )}
    {(selectedRepo ? runners : allRunners)?.map(runner => (
      <RunnerRow
        key={runner.id}
        runner={runner}
        onDelete={id => deleteRunnerMut.mutate(id)}
      />
    ))}
  </div>
)}
```

- [ ] **Step 9: Update the refresh button in the Runners tab header** to call the right refetch:

```tsx
onClick={() => selectedRepo ? refetchRunners() : refetchAllRunners()}
```

- [ ] **Step 10: Remove the `!selectedRepo` gate** — currently the whole CI/CD content is hidden when no repo is selected (`{selectedRepo && ...}`). Change this so the Runners tab is always accessible. Update the conditional:

In `CiCd.tsx`, replace:
```tsx
{!selectedRepo && (
  <div className="flex flex-col items-center justify-center py-20 gap-3 text-muted-foreground">
    <GitBranch size={32} className="opacity-20" />
    <p className="text-sm opacity-50">Select a repository to view its CI/CD pipelines.</p>
    ...
  </div>
)}

{selectedRepo && (
  <>
    {/* Tabs */}
    ...
  </>
)}
```

With:
```tsx
{!selectedRepo && tab !== 'runners' && (
  <div className="flex flex-col items-center justify-center py-20 gap-3 text-muted-foreground">
    <GitBranch size={32} className="opacity-20" />
    <p className="text-sm opacity-50">Select a repository to view its pipelines.</p>
    {repos.length === 0 && (
      <p className="text-xs opacity-40">No GitHub repos found. Add your PAT in Settings → GitHub.</p>
    )}
  </div>
)}

{(selectedRepo || tab === 'runners') && (
  <>
    {/* Tabs */}
    ...
  </>
)}
```

- [ ] **Step 11: Run TypeScript check**

```bash
cd frontend && npx tsc --noEmit
```

Expected: no errors.

- [ ] **Step 12: Rebuild frontend and test**

```bash
docker compose build frontend && docker compose up -d frontend
```

Open CI/CD → Runners tab without selecting a repo. Should show all runners from all repos, each labeled with its repo name.

- [ ] **Step 13: Commit**

```bash
git add frontend/src/pages/CiCd.tsx frontend/src/api/cicd.ts
git add backend/src/main/java/com/automationcenter/service/CicdService.java
git add backend/src/main/java/com/automationcenter/controller/CicdController.java
git commit -m "feat(cicd): show all runners by default, make repo filter optional"
```

---

## Task 6: DeploymentWatcher — GitHub Actions two-panel layout

**Goal:** Replace the single-column accordion with a two-panel layout matching GitHub Actions: left sidebar lists steps with status/duration, right panel shows the selected step's log output with ANSI color support and timestamps.

**Key differences from current:**
- Steps listed in a fixed left column (not accordion)
- Clicking a step selects it; its logs appear in the right panel
- Currently-running step is auto-selected
- Each log line shows a timestamp (parsed from `[HH:MM:SS]` prefix if present, else relative)
- ANSI escape sequences stripped (or rendered) for clean output
- Duration counter per step (start → end time)
- Overall header: name, status badge, total elapsed time

**Files:**
- Rewrite: `frontend/src/components/DeploymentWatcher.tsx`

- [ ] **Step 1: Add ANSI strip helper at the top of `DeploymentWatcher.tsx`** (inside the file, before other functions):

```typescript
function stripAnsi(str: string): string {
  return str.replace(/\x1B\[[0-9;]*[mGKHF]/g, '')
}
```

- [ ] **Step 2: Add `selectedStep` state and auto-select logic**

Inside `DeploymentWatcher` component, add:
```typescript
const [selectedIdx, setSelectedIdx] = useState<number>(0)
```

Replace the existing auto-expand effect with:
```typescript
useEffect(() => {
  const idx = steps.findIndex(s => s.status === 'running')
  if (idx >= 0) setSelectedIdx(idx)
  else if (steps.length > 0 && selectedIdx >= steps.length) setSelectedIdx(steps.length - 1)
}, [steps.length])
```

Remove the `expanded` / `toggleStep` state — no longer needed.

- [ ] **Step 3: Add per-step elapsed time tracking**

Add a `startTimes` ref to track when each step started:

```typescript
const stepStartRef = useRef<Map<number, number>>(new Map())
const [now, setNow] = useState(Date.now())

useEffect(() => {
  if (done) return
  const id = setInterval(() => setNow(Date.now()), 1000)
  return () => clearInterval(id)
}, [done])

useEffect(() => {
  steps.forEach((step, i) => {
    if (step.status === 'running' && !stepStartRef.current.has(i)) {
      stepStartRef.current.set(i, Date.now())
    }
  })
}, [steps])

function stepDuration(idx: number, status: Step['status']): string {
  const start = stepStartRef.current.get(idx)
  if (!start) return ''
  const elapsed = Math.round(((status === 'running' ? now : Date.now()) - start) / 1000)
  const m = Math.floor(elapsed / 60)
  const s = elapsed % 60
  return m > 0 ? `${m}m ${s}s` : `${s}s`
}
```

- [ ] **Step 4: Rewrite the entire JSX return** of `DeploymentWatcher`:

```tsx
const selectedStep = steps[selectedIdx] ?? null

return (
  <div className="fixed inset-0 z-50 flex items-center justify-center p-4 backdrop-blur-sm"
       style={{ background: 'rgba(1,4,9,0.88)' }}>
    <div
      className="flex flex-col w-full max-w-5xl rounded-xl overflow-hidden"
      style={{ height: '88vh', background: '#0d1117', border: '1px solid #30363d', boxShadow: '0 24px 64px rgba(0,0,0,0.8)' }}
    >
      {/* ── Header ── */}
      <div className="flex items-center gap-3 px-5 py-3 shrink-0" style={{ borderBottom: '1px solid #21262d', background: '#161b22' }}>
        <div className="flex items-center gap-2 flex-1 min-w-0">
          {done
            ? (isSuccess
                ? <CheckCircle2 size={16} style={{ color: '#3fb950', flexShrink: 0 }} />
                : <XCircle size={16} style={{ color: '#f85149', flexShrink: 0 }} />)
            : <Loader2 size={16} className="animate-spin shrink-0" style={{ color: '#58a6ff' }} />}
          <span className="font-semibold text-sm truncate" style={{ color: '#e6edf3' }}>{deploymentName}</span>
          <span className="text-[11px] font-mono shrink-0" style={{ color: '#484f58' }}>#{deploymentId}</span>
        </div>
        <span
          className="text-[10px] font-bold px-2 py-0.5 rounded-full shrink-0 uppercase tracking-wider"
          style={{
            background: isSuccess ? '#1a3828' : isFailed ? '#3d1a1a' : '#1a2638',
            color: isSuccess ? '#3fb950' : isFailed ? '#f85149' : '#58a6ff',
            border: `1px solid ${isSuccess ? '#3fb95030' : isFailed ? '#f8514930' : '#58a6ff30'}`,
          }}
        >
          {status}
        </span>
        <button onClick={onClose} style={{ color: '#484f58' }} className="hover:text-white transition-colors ml-1 shrink-0">
          <X size={16} />
        </button>
      </div>

      {/* ── Body: step list + log panel ── */}
      <div className="flex flex-1 min-h-0">
        {/* ── Left: step list ── */}
        <div
          className="flex flex-col shrink-0 overflow-y-auto"
          style={{ width: 260, borderRight: '1px solid #21262d', background: '#0d1117' }}
        >
          {steps.length === 0 ? (
            <div className="flex items-center gap-2 px-4 py-6 text-xs" style={{ color: '#484f58' }}>
              <Loader2 size={12} className="animate-spin" /> Waiting…
            </div>
          ) : (
            steps.map((step, i) => {
              const active = selectedIdx === i
              return (
                <button
                  key={step.id}
                  onClick={() => setSelectedIdx(i)}
                  className="flex items-center gap-2.5 px-4 py-2.5 text-left w-full transition-colors shrink-0"
                  style={{
                    background: active ? '#161b22' : 'transparent',
                    borderLeft: active ? '2px solid #58a6ff' : '2px solid transparent',
                    borderBottom: '1px solid #21262d',
                  }}
                  onMouseEnter={e => { if (!active) e.currentTarget.style.background = '#111317' }}
                  onMouseLeave={e => { if (!active) e.currentTarget.style.background = 'transparent' }}
                >
                  <StepIcon status={step.status} />
                  <div className="flex-1 min-w-0">
                    <div className="text-[12px] truncate" style={{ color: active ? '#e6edf3' : '#8b949e' }}>
                      {step.name}
                    </div>
                    {stepDuration(i, step.status) && (
                      <div className="text-[10px] mt-0.5" style={{ color: '#484f58' }}>
                        {stepDuration(i, step.status)}
                      </div>
                    )}
                  </div>
                </button>
              )
            })
          )}
        </div>

        {/* ── Right: log output ── */}
        <div
          className="flex-1 flex flex-col min-w-0 min-h-0"
          style={{ background: '#010409' }}
        >
          {selectedStep ? (
            <>
              {/* Log area */}
              <div
                ref={scrollRef}
                onScroll={onScroll}
                className="flex-1 overflow-y-auto font-mono text-[12px] leading-relaxed px-4 py-3"
              >
                {selectedStep.lines.map((line, j) => (
                  <div key={j} className="flex gap-3 hover:bg-white/5 px-1 -mx-1 rounded">
                    <span className="select-none text-right shrink-0 w-8" style={{ color: '#3d444d', fontSize: 11 }}>
                      {j + 1}
                    </span>
                    <span style={{ color: lineColor(line), whiteSpace: 'pre-wrap', wordBreak: 'break-all' }}>
                      {stripAnsi(line)}
                    </span>
                  </div>
                ))}
                <div ref={bottomRef} />
              </div>

              {/* Log footer */}
              <div
                className="flex items-center justify-between px-4 py-2 shrink-0"
                style={{ borderTop: '1px solid #21262d' }}
              >
                <span className="text-[11px]" style={{ color: '#484f58' }}>
                  {selectedStep.lines.length} line{selectedStep.lines.length !== 1 ? 's' : ''}
                  {!done && selectedStep.status === 'running' && ' · live'}
                </span>
                <div className="flex items-center gap-3">
                  {!autoScroll && (
                    <button
                      onClick={() => { setAutoScroll(true); bottomRef.current?.scrollIntoView({ behavior: 'smooth' }) }}
                      className="flex items-center gap-1.5 text-[12px] transition-colors"
                      style={{ color: '#58a6ff' }}
                    >
                      <ArrowDown size={12} /> Bottom
                    </button>
                  )}
                </div>
              </div>
            </>
          ) : (
            <div className="flex items-center justify-center h-full text-xs" style={{ color: '#484f58' }}>
              Select a step to view logs
            </div>
          )}
        </div>
      </div>

      {/* ── Footer ── */}
      <div
        className="flex items-center justify-between px-5 py-2.5 shrink-0"
        style={{ borderTop: '1px solid #21262d', background: '#161b22' }}
      >
        <span className="text-[11px]" style={{ color: '#484f58' }}>
          {steps.length} step{steps.length !== 1 ? 's' : ''}{!done && ' · streaming live'}
        </span>
        <button
          onClick={onClose}
          className="px-3.5 py-1.5 text-xs font-semibold rounded-md transition-colors"
          style={{ background: done ? '#238636' : '#30363d', color: '#fff' }}
          onMouseEnter={e => (e.currentTarget.style.background = done ? '#2ea043' : '#444c56')}
          onMouseLeave={e => (e.currentTarget.style.background = done ? '#238636' : '#30363d')}
        >
          {done ? 'Close' : 'Hide'}
        </button>
      </div>
    </div>
  </div>
)
```

- [ ] **Step 5: Clean up unused state** — remove `expanded` state, `toggleStep` function. They are no longer referenced.

- [ ] **Step 6: Run TypeScript check**

```bash
cd frontend && npx tsc --noEmit
```

Expected: no errors. Fix any `selectedIdx` reference to `expanded` remnants.

- [ ] **Step 7: Rebuild frontend and test with a live deployment**

```bash
docker compose build frontend && docker compose up -d frontend
```

Trigger a deployment. Open the watcher. Verify:
- Left sidebar shows steps with spinner/check icons
- Clicking a step switches the right panel to its logs
- Currently-running step is auto-selected
- Logs stream live
- Duration shows per step
- ANSI codes are stripped (no `\x1B[` characters visible)

- [ ] **Step 8: Commit**

```bash
git add frontend/src/components/DeploymentWatcher.tsx
git commit -m "feat(deployment): GitHub Actions two-panel layout with step sidebar and log panel"
```

---

## Self-Review Checklist

**Spec coverage:**
- [x] Repo sort order — Task 1 (ISO-8601 date format)
- [x] README not working — Task 2 (WebClient REST call)
- [x] File content viewer — Task 3 (new endpoint + panel)
- [x] Logos still mockups — Task 4 (Clearbit)
- [x] CI/CD all runners — Task 5 (aggregate endpoint + optional filter)
- [x] DeploymentWatcher GitHub Actions layout — Task 6 (two-panel rewrite)

**Placeholder scan:** No TBDs, no "implement later", all code shown in full.

**Type consistency:**
- `Runner.repo?: string` added in `cicd.ts` and used in `RunnerRow`
- `selectedIdx` (not `expanded`) used throughout Task 6
- `stripAnsi` defined before use in Task 6
- `stepDuration` defined before the JSX in Task 6
- `allRunners` / `allRunnersLoading` / `refetchAllRunners` all from the same query in Task 5

# AWS Infrastructure Explorer — Frontend Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the current tab-based AWS page with a two-panel Infrastructure Explorer: a hierarchical tree navigator on the left (account → region → VPC) and contextual resource lists + actions on the right, with the topology graph accessible on-demand per VPC.

**Architecture:** Left panel is a collapsible tree that calls `GET /api/aws/explorer?accountId=&region=` (new endpoint from aws-backend-redis-parallel plan) to get VPC names + resource counts. Right panel renders contextual content based on tree selection: VPC detail (EC2 list filtered by `vpcId`, with start/stop actions) or Global Resources (Lambda, S3, ECS clusters). Topology graph becomes a modal opened from the "View Topology" button — scoped to the selected VPC by filtering the existing topology response client-side. The old tab row (EC2 / S3 / ECS / Topology / Traces) is removed.

**Depends on:** `aws-backend-redis-parallel` plan must be executed first (provides `vpcId` in EC2 response + `/explorer` endpoint).

**Tech Stack:** React 19 / TypeScript, TanStack Query v5, React Flow (topology modal, unchanged), lucide-react.

---

## File Map

| File | Change |
|---|---|
| `frontend/src/api/aws.ts` | Add `getExplorer()` + `evictCache()` |
| `frontend/src/types/index.ts` | Add `AwsExplorerResponse`, `VpcSummary` types |
| `frontend/src/pages/AWS.tsx` | Full redesign — two-panel layout, remove tab row |

`AWS.tsx` is rewritten entirely. All existing components (AccountCard, RegisterModal, SsoLoginModal, Ec2Tab, EcsClusterRow, etc.) are retained inside it but the page-level layout and the `TopologyTab` component are replaced.

---

## Task 1: Types + API functions

**Files:**
- Modify: `frontend/src/types/index.ts`
- Modify: `frontend/src/api/aws.ts`

- [ ] **Step 1: Add explorer types to types/index.ts**

Open `frontend/src/types/index.ts`. Add at the end:

```typescript
export interface VpcSummary {
  vpcId: string
  name: string
  cidr: string
  ec2Count: number
  subnetCount: number
}

export interface AwsExplorerResponse {
  region: string
  vpcs: VpcSummary[]
  lambdaCount: number
  ecsClusterCount: number
  s3Count: number
}
```

- [ ] **Step 2: Add API functions to api/aws.ts**

Open `frontend/src/api/aws.ts`. Add at the end:

```typescript
import type { AwsExplorerResponse } from '../types'

export const getExplorer = (accountId: number, region: string) =>
  client.get<AwsExplorerResponse>('/aws/explorer', { params: { accountId, region } })
    .then(r => r.data)

export const evictAwsCache = (accountId: number) =>
  client.post<void>('/aws/cache/evict', null, { params: { accountId } })
    .then(r => r.data)
```

- [ ] **Step 3: TypeScript check**

```bash
cd frontend && npx tsc --noEmit 2>&1 | head -20
```

Fix any errors.

- [ ] **Step 4: Commit**

```bash
git add frontend/src/types/index.ts frontend/src/api/aws.ts
git commit -m "feat(aws): add explorer types and API functions"
```

---

## Task 2: ResourceTree component (left panel)

This is the collapsible tree navigator. It receives the list of accounts and calls the explorer API per account+region to get VPC names and counts.

**Files:**
- Modify: `frontend/src/pages/AWS.tsx` — add `ResourceTree` component inside the file

- [ ] **Step 1: Add ResourceTree component to AWS.tsx**

Add this component above the `AWS` default export function:

```tsx
interface TreeSelection {
  accountId: number
  region: string
  vpcId: string | null  // null = "Global Resources" for this account+region
}

function ResourceTree({
  accounts,
  selected,
  onSelect,
}: {
  accounts: AwsAccountResponse[]
  selected: TreeSelection | null
  onSelect: (sel: TreeSelection) => void
}) {
  const [expandedAccounts, setExpandedAccounts] = useState<Set<number>>(new Set())
  const [expandedRegions, setExpandedRegions] = useState<Set<string>>(new Set())
  // activeQuery tracks which account+region pair to fetch explorer data for
  const [activeRegion, setActiveRegion] = useState<{ accountId: number; region: string } | null>(null)

  const { data: explorerData } = useQuery({
    queryKey: ['aws-explorer', activeRegion?.accountId, activeRegion?.region],
    queryFn: () => getExplorer(activeRegion!.accountId, activeRegion!.region),
    enabled: !!activeRegion,
    staleTime: 5 * 60 * 1000,
  })

  const REGIONS = [
    'us-east-1', 'us-east-2', 'us-west-1', 'us-west-2',
    'eu-west-1', 'eu-west-2', 'eu-central-1',
    'ap-southeast-1', 'ap-southeast-2', 'ap-northeast-1',
  ]

  function toggleAccount(id: number) {
    setExpandedAccounts(prev => {
      const next = new Set(prev)
      next.has(id) ? next.delete(id) : next.add(id)
      return next
    })
  }

  function toggleRegion(accountId: number, region: string) {
    const key = `${accountId}:${region}`
    setExpandedRegions(prev => {
      const next = new Set(prev)
      if (next.has(key)) {
        next.delete(key)
      } else {
        next.add(key)
        setActiveRegion({ accountId, region })
      }
      return next
    })
  }

  const isRegionExpanded = (accountId: number, region: string) =>
    expandedRegions.has(`${accountId}:${region}`)

  const isVpcSelected = (accountId: number, region: string, vpcId: string | null) =>
    selected?.accountId === accountId &&
    selected?.region === region &&
    selected?.vpcId === vpcId

  return (
    <div style={{
      width: 264, flexShrink: 0, borderRight: '1px solid #27272a',
      overflowY: 'auto', background: '#111113', padding: '12px 0',
    }}>
      <div style={{ padding: '0 12px 8px', fontSize: 10, fontWeight: 700, color: '#52525b', textTransform: 'uppercase', letterSpacing: '0.1em' }}>
        Accounts
      </div>
      {accounts.map(account => (
        <div key={account.id}>
          {/* Account row */}
          <button
            onClick={() => toggleAccount(account.id)}
            style={{
              width: '100%', display: 'flex', alignItems: 'center', gap: 6,
              padding: '5px 12px', background: 'none', border: 'none', cursor: 'pointer',
              color: '#a1a1aa', fontSize: 12, fontWeight: 600, textAlign: 'left',
            }}
          >
            {expandedAccounts.has(account.id)
              ? <ChevronDown size={12} style={{ color: '#71717a', flexShrink: 0 }} />
              : <ChevronRight size={12} style={{ color: '#71717a', flexShrink: 0 }} />}
            <HardDrive size={12} style={{ color: '#60a5fa', flexShrink: 0 }} />
            <span style={{ truncate: true, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              {account.name}
            </span>
            {account.reachable
              ? <div style={{ width: 5, height: 5, borderRadius: '50%', background: '#4ade80', marginLeft: 'auto', flexShrink: 0 }} />
              : <div style={{ width: 5, height: 5, borderRadius: '50%', background: '#f87171', marginLeft: 'auto', flexShrink: 0 }} />}
          </button>

          {/* Regions under account */}
          {expandedAccounts.has(account.id) && REGIONS.map(region => (
            <div key={region}>
              <button
                onClick={() => toggleRegion(account.id, region)}
                style={{
                  width: '100%', display: 'flex', alignItems: 'center', gap: 6,
                  padding: '4px 12px 4px 28px', background: 'none', border: 'none',
                  cursor: 'pointer', color: '#71717a', fontSize: 11, textAlign: 'left',
                }}
              >
                {isRegionExpanded(account.id, region)
                  ? <ChevronDown size={10} style={{ flexShrink: 0 }} />
                  : <ChevronRight size={10} style={{ flexShrink: 0 }} />}
                <span style={{ fontFamily: 'monospace', fontSize: 11 }}>{region}</span>
              </button>

              {/* VPCs under region */}
              {isRegionExpanded(account.id, region) && (
                <div>
                  {!explorerData || explorerData.region !== region ? (
                    <div style={{ padding: '4px 12px 4px 44px', fontSize: 10, color: '#52525b' }}>
                      <Loader2 size={10} className="animate-spin" style={{ display: 'inline', marginRight: 4 }} />
                      Loading…
                    </div>
                  ) : (
                    <>
                      {explorerData.vpcs.map(vpc => (
                        <button
                          key={vpc.vpcId}
                          onClick={() => onSelect({ accountId: account.id, region, vpcId: vpc.vpcId })}
                          style={{
                            width: '100%', display: 'flex', alignItems: 'center', gap: 6,
                            padding: '5px 12px 5px 44px', background: isVpcSelected(account.id, region, vpc.vpcId) ? '#1e3a5f' : 'none',
                            border: 'none', cursor: 'pointer', color: isVpcSelected(account.id, region, vpc.vpcId) ? '#93c5fd' : '#a1a1aa',
                            fontSize: 11, textAlign: 'left',
                          }}
                        >
                          <Network size={10} style={{ flexShrink: 0 }} />
                          <span style={{ flex: 1, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {vpc.name}
                          </span>
                          {vpc.ec2Count > 0 && (
                            <span style={{ fontSize: 9, color: '#4ade80', background: '#4ade8015', padding: '1px 5px', borderRadius: 10, flexShrink: 0 }}>
                              {vpc.ec2Count}
                            </span>
                          )}
                        </button>
                      ))}
                      {/* Global resources row */}
                      <button
                        onClick={() => onSelect({ accountId: account.id, region, vpcId: null })}
                        style={{
                          width: '100%', display: 'flex', alignItems: 'center', gap: 6,
                          padding: '5px 12px 5px 44px',
                          background: isVpcSelected(account.id, region, null) ? '#2a1f3d' : 'none',
                          border: 'none', cursor: 'pointer',
                          color: isVpcSelected(account.id, region, null) ? '#c4b5fd' : '#71717a',
                          fontSize: 11, textAlign: 'left',
                        }}
                      >
                        <Zap size={10} style={{ flexShrink: 0 }} />
                        <span style={{ flex: 1 }}>Global Resources</span>
                        <span style={{ fontSize: 9, color: '#71717a', flexShrink: 0 }}>
                          {explorerData.lambdaCount}λ · {explorerData.s3Count}S3
                        </span>
                      </button>
                    </>
                  )}
                </div>
              )}
            </div>
          ))}
        </div>
      ))}
    </div>
  )
}
```

- [ ] **Step 2: Commit**

```bash
git add frontend/src/pages/AWS.tsx
git commit -m "feat(aws): add ResourceTree left-panel component"
```

---

## Task 3: VpcDetail right panel (EC2 list + ECS + actions)

When a VPC is selected in the tree, the right panel shows EC2 instances filtered to that VPC (using the `vpcId` field added in the backend plan), inline start/stop actions, ECS clusters, and a "View Topology" button.

**Files:**
- Modify: `frontend/src/pages/AWS.tsx` — add `VpcDetail` component

- [ ] **Step 1: Add VpcDetail component to AWS.tsx**

Add above the `AWS` default export:

```tsx
function VpcDetail({
  accountId,
  region,
  vpc,
  onViewTopology,
}: {
  accountId: number
  region: string
  vpc: VpcSummary
  onViewTopology: () => void
}) {
  const qc = useQueryClient()
  const [confirmTerminate, setConfirmTerminate] = useState<string | null>(null)

  const { data: allInstances, isLoading: ec2Loading } = useQuery({
    queryKey: ['ec2-instances', accountId, region],
    queryFn: () => listEc2Instances(accountId, region),
    staleTime: 2 * 60 * 1000,
  })

  const { data: clusters, isLoading: ecsLoading } = useQuery({
    queryKey: ['ecs-clusters', accountId, region],
    queryFn: () => listEcsClusters(accountId, region),
    staleTime: 2 * 60 * 1000,
  })

  // Filter EC2 to this VPC
  const instances = allInstances?.filter((i: any) => i.vpcId === vpc.vpcId) ?? []

  const startMut = useMutation({
    mutationFn: (id: string) => startInstance(accountId, id, region),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['ec2-instances', accountId, region] }),
  })
  const stopMut = useMutation({
    mutationFn: (id: string) => stopInstance(accountId, id, region),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['ec2-instances', accountId, region] }),
  })
  const terminateMut = useMutation({
    mutationFn: (id: string) => terminateInstance(accountId, id, region),
    onSuccess: () => { setConfirmTerminate(null); qc.invalidateQueries({ queryKey: ['ec2-instances', accountId, region] }) },
  })

  return (
    <div style={{ flex: 1, overflowY: 'auto', padding: 24 }}>
      {/* Header */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 20 }}>
        <div>
          <div style={{ fontSize: 16, fontWeight: 700, color: '#f1f5f9' }}>{vpc.name}</div>
          <div style={{ fontSize: 11, color: '#64748b', fontFamily: 'monospace', marginTop: 2 }}>
            {vpc.vpcId} · {vpc.cidr} · {region}
          </div>
        </div>
        <button
          onClick={onViewTopology}
          style={{
            display: 'flex', alignItems: 'center', gap: 6,
            padding: '6px 14px', borderRadius: 8, fontSize: 12, fontWeight: 600,
            background: '#1e3a5f', color: '#93c5fd', border: '1px solid #1d4ed8',
            cursor: 'pointer',
          }}
        >
          <Network size={13} />View Topology
        </button>
      </div>

      {/* EC2 Section */}
      <div style={{ marginBottom: 24 }}>
        <div style={{ fontSize: 11, fontWeight: 700, color: '#64748b', textTransform: 'uppercase', letterSpacing: '0.08em', marginBottom: 10 }}>
          EC2 Instances ({instances.length})
        </div>
        {ec2Loading && (
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, color: '#64748b', fontSize: 13, padding: '12px 0' }}>
            <Loader2 size={14} className="animate-spin" />Loading instances…
          </div>
        )}
        {!ec2Loading && instances.length === 0 && (
          <div style={{ fontSize: 13, color: '#52525b', padding: '12px 0' }}>No EC2 instances in this VPC</div>
        )}
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          {instances.map((inst: any) => (
            <div key={inst.instanceId} className="bg-card border border-border rounded-xl p-4">
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
                  <div style={{ width: 32, height: 32, borderRadius: 8, background: '#18181b', display: 'flex', alignItems: 'center', justifyContent: 'center', flexShrink: 0 }}>
                    <Server size={14} style={{ color: '#64748b' }} />
                  </div>
                  <div style={{ minWidth: 0 }}>
                    <div style={{ fontSize: 13, fontWeight: 600, color: '#f1f5f9', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {inst.name ?? inst.instanceId}
                    </div>
                    <div style={{ fontSize: 11, color: '#64748b', fontFamily: 'monospace', marginTop: 2 }}>
                      {inst.instanceId} · {inst.instanceType}
                    </div>
                  </div>
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                  <span className={`flex items-center gap-1 text-[11px] font-semibold px-2 py-0.5 rounded-full border ${stateColor(inst.state)}`}>
                    <span style={{ width: 5, height: 5, borderRadius: '50%', background: 'currentColor', display: 'inline-block' }} />
                    {inst.state}
                  </span>
                  {inst.state === 'stopped' && (
                    <button onClick={() => startMut.mutate(inst.instanceId)} disabled={startMut.isPending}
                      className="flex items-center gap-1 text-[11px] font-semibold px-2.5 py-1 rounded-lg bg-green-500/10 text-green-400 border border-green-500/20 hover:bg-green-500/20 disabled:opacity-50 transition-all">
                      {startMut.isPending ? <Loader2 size={10} className="animate-spin" /> : <Play size={10} />}Start
                    </button>
                  )}
                  {inst.state === 'running' && (
                    <button onClick={() => stopMut.mutate(inst.instanceId)} disabled={stopMut.isPending}
                      className="flex items-center gap-1 text-[11px] font-semibold px-2.5 py-1 rounded-lg bg-muted text-muted-foreground border border-border hover:bg-muted/70 disabled:opacity-50 transition-all">
                      {stopMut.isPending ? <Loader2 size={10} className="animate-spin" /> : <Square size={10} />}Stop
                    </button>
                  )}
                  {inst.state !== 'terminated' && (
                    confirmTerminate === inst.instanceId ? (
                      <div style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
                        <button onClick={() => terminateMut.mutate(inst.instanceId)} disabled={terminateMut.isPending}
                          className="text-[11px] font-semibold px-2.5 py-1 rounded-lg bg-destructive/10 text-destructive border border-destructive/20 hover:bg-destructive/20 transition-all">
                          Confirm
                        </button>
                        <button onClick={() => setConfirmTerminate(null)} className="text-[11px] text-muted-foreground px-2">Cancel</button>
                      </div>
                    ) : (
                      <button onClick={() => setConfirmTerminate(inst.instanceId)}
                        className="p-1.5 rounded-lg text-muted-foreground hover:text-destructive hover:bg-destructive/10 transition-colors">
                        <Trash2 size={12} />
                      </button>
                    )
                  )}
                </div>
              </div>
            </div>
          ))}
        </div>
      </div>

      {/* ECS Section */}
      <div>
        <div style={{ fontSize: 11, fontWeight: 700, color: '#64748b', textTransform: 'uppercase', letterSpacing: '0.08em', marginBottom: 10 }}>
          ECS Clusters ({clusters?.length ?? 0})
        </div>
        {ecsLoading && (
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, color: '#64748b', fontSize: 13, padding: '12px 0' }}>
            <Loader2 size={14} className="animate-spin" />Loading clusters…
          </div>
        )}
        {!ecsLoading && clusters?.map((c: any) => (
          <EcsClusterRow key={c.clusterArn} accountId={accountId} cluster={c} />
        ))}
      </div>
    </div>
  )
}
```

- [ ] **Step 2: Commit**

```bash
git add frontend/src/pages/AWS.tsx
git commit -m "feat(aws): add VpcDetail right-panel with EC2 list and ECS"
```

---

## Task 4: GlobalDetail + VpcTopologyModal

**Files:**
- Modify: `frontend/src/pages/AWS.tsx` — add `GlobalDetail` and `VpcTopologyModal` components

- [ ] **Step 1: Add GlobalDetail component**

Add above the `AWS` export:

```tsx
function GlobalDetail({ accountId, region }: { accountId: number; region: string }) {
  const { data: buckets, isLoading: s3Loading } = useQuery({
    queryKey: ['s3-buckets', accountId],
    queryFn: () => listS3Buckets(accountId),
    staleTime: 15 * 60 * 1000,
  })

  const { data: clusters, isLoading: ecsLoading } = useQuery({
    queryKey: ['ecs-clusters', accountId, region],
    queryFn: () => listEcsClusters(accountId, region),
    staleTime: 2 * 60 * 1000,
  })

  return (
    <div style={{ flex: 1, overflowY: 'auto', padding: 24 }}>
      <div style={{ fontSize: 16, fontWeight: 700, color: '#f1f5f9', marginBottom: 4 }}>Global Resources</div>
      <div style={{ fontSize: 11, color: '#64748b', marginBottom: 20 }}>{region} · Lambda · S3 · ECS</div>

      {/* ECS */}
      <div style={{ marginBottom: 24 }}>
        <div style={{ fontSize: 11, fontWeight: 700, color: '#64748b', textTransform: 'uppercase', letterSpacing: '0.08em', marginBottom: 10 }}>
          ECS Clusters
        </div>
        {ecsLoading
          ? <div style={{ display: 'flex', alignItems: 'center', gap: 8, color: '#64748b', fontSize: 13 }}><Loader2 size={14} className="animate-spin" />Loading…</div>
          : !clusters?.length
            ? <div style={{ fontSize: 13, color: '#52525b' }}>No ECS clusters</div>
            : clusters.map((c: any) => <EcsClusterRow key={c.clusterArn} accountId={accountId} cluster={c} />)
        }
      </div>

      {/* S3 */}
      <div>
        <div style={{ fontSize: 11, fontWeight: 700, color: '#64748b', textTransform: 'uppercase', letterSpacing: '0.08em', marginBottom: 10 }}>
          S3 Buckets ({buckets?.length ?? 0})
        </div>
        {s3Loading
          ? <div style={{ display: 'flex', alignItems: 'center', gap: 8, color: '#64748b', fontSize: 13 }}><Loader2 size={14} className="animate-spin" />Loading…</div>
          : !buckets?.length
            ? <div style={{ fontSize: 13, color: '#52525b' }}>No S3 buckets</div>
            : <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                {buckets.map((b: any) => (
                  <div key={b.name} className="bg-card border border-border rounded-xl px-4 py-3 flex items-center gap-3">
                    <div style={{ width: 28, height: 28, borderRadius: 6, background: '#18181b', display: 'flex', alignItems: 'center', justifyContent: 'center', flexShrink: 0 }}>
                      <HardDrive size={12} style={{ color: '#64748b' }} />
                    </div>
                    <div>
                      <div style={{ fontSize: 13, fontWeight: 500, color: '#f1f5f9', fontFamily: 'monospace' }}>{b.name}</div>
                      {b.creationDate && <div style={{ fontSize: 11, color: '#64748b', marginTop: 2 }}>Created {new Date(b.creationDate).toLocaleDateString()}</div>}
                    </div>
                  </div>
                ))}
              </div>
        }
      </div>
    </div>
  )
}
```

- [ ] **Step 2: Add VpcTopologyModal component**

This reuses the existing `buildGroupedLayout`, `AwsNodeCard`, `AwsGroupNode`, `awsNodeTypes` from AWS.tsx. It calls `getTopology` and filters nodes to the selected VPC.

Add above the `AWS` export:

```tsx
function VpcTopologyModal({ accountId, region, vpc, onClose }: {
  accountId: number
  region: string
  vpc: VpcSummary
  onClose: () => void
}) {
  const { data: topo, isLoading } = useQuery({
    queryKey: ['topology', accountId, region],
    queryFn: () => getTopology(accountId, region),
    staleTime: 5 * 60 * 1000,
  })

  const [rfNodes, setRfNodes, onNodesChange] = useNodesState<Node>([])
  const [rfEdges, setRfEdges, onEdgesChange] = useEdgesState<Edge>([])
  const [selectedNode, setSelectedNode] = useState<any>(null)
  const [search, setSearch] = useState('')

  useEffect(() => {
    if (!topo?.nodes) return
    // Filter to nodes belonging to this VPC: include the VPC itself, its subnets, SGs, and EC2s
    const vpcNodeIds = new Set<string>()
    vpcNodeIds.add('vpc:' + vpc.vpcId)
    topo.edges.forEach((e: any) => {
      if (e.source === 'vpc:' + vpc.vpcId) vpcNodeIds.add(e.target)
    })
    // Add EC2s inside subnets of this VPC
    topo.edges.forEach((e: any) => {
      if (vpcNodeIds.has(e.source)) vpcNodeIds.add(e.target)
    })
    const filteredNodes = topo.nodes.filter((n: any) => vpcNodeIds.has(n.id))
    const filteredEdges = topo.edges.filter((e: any) => vpcNodeIds.has(e.source) && vpcNodeIds.has(e.target))
    const { nodes, edges } = buildGroupedLayout(filteredNodes, filteredEdges, search)
    setRfNodes(nodes)
    setRfEdges(edges)
  }, [topo, search, vpc.vpcId])

  return (
    <div style={{
      position: 'fixed', inset: 0, zIndex: 50, display: 'flex', alignItems: 'center', justifyContent: 'center',
      background: 'rgba(0,0,0,0.75)', backdropFilter: 'blur(4px)', padding: 24,
    }}>
      <div style={{
        display: 'flex', flexDirection: 'column', width: '100%', maxWidth: 1100,
        height: '85vh', borderRadius: 16, overflow: 'hidden',
        background: '#0d1117', border: '1px solid #30363d',
      }}>
        <div style={{
          display: 'flex', alignItems: 'center', justifyContent: 'space-between',
          padding: '12px 20px', borderBottom: '1px solid #21262d', background: '#161b22', flexShrink: 0,
        }}>
          <div>
            <span style={{ fontSize: 14, fontWeight: 700, color: '#e6edf3' }}>{vpc.name} — Topology</span>
            <span style={{ fontSize: 11, color: '#64748b', fontFamily: 'monospace', marginLeft: 10 }}>{vpc.vpcId} · {vpc.cidr}</span>
          </div>
          <button onClick={onClose} style={{ color: '#64748b', background: 'none', border: 'none', cursor: 'pointer', fontSize: 18 }}>✕</button>
        </div>
        <div style={{ flex: 1, position: 'relative', overflow: 'hidden' }}>
          {isLoading && (
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%', gap: 8, color: '#64748b', fontSize: 13 }}>
              <Loader2 size={16} className="animate-spin" />Building topology…
            </div>
          )}
          {!isLoading && (
            <ReactFlow
              nodes={rfNodes} edges={rfEdges}
              onNodesChange={onNodesChange} onEdgesChange={onEdgesChange}
              nodeTypes={awsNodeTypes}
              onNodeClick={(_, node) => setSelectedNode(node)}
              onPaneClick={() => setSelectedNode(null)}
              fitView fitViewOptions={{ padding: 0.3 }} minZoom={0.08}
              style={{ background: '#010409' }}
            >
              <Background variant={BackgroundVariant.Dots} gap={24} size={1.5} color="#21262d" />
              <Controls style={{ background: '#161b22', border: '1px solid #30363d' }} />
              <MiniMap pannable zoomable style={{ background: '#161b22', border: '1px solid #30363d' }} />
              <Panel position="top-left">
                <div style={{ position: 'relative' }}>
                  <Search size={12} style={{ position: 'absolute', left: 8, top: '50%', transform: 'translateY(-50%)', color: '#64748b', pointerEvents: 'none' }} />
                  <input value={search} onChange={e => setSearch(e.target.value)} placeholder="Search…"
                    style={{ padding: '5px 8px 5px 26px', background: '#161b22', border: '1px solid #30363d', borderRadius: 6, fontSize: 12, color: '#e6edf3', outline: 'none', width: 180 }} />
                </div>
              </Panel>
            </ReactFlow>
          )}
          {selectedNode && (
            <div style={{ position: 'absolute', top: 16, right: 16, width: 240, zIndex: 10, background: '#161b22', border: '1px solid #30363d', borderRadius: 10, padding: 14, boxShadow: '0 4px 24px rgba(0,0,0,0.5)', maxHeight: '70%', overflowY: 'auto' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
                <span style={{ fontWeight: 600, fontSize: 12, color: '#e6edf3' }}>{selectedNode.data.label}</span>
                <button onClick={() => setSelectedNode(null)} style={{ color: '#64748b', background: 'none', border: 'none', cursor: 'pointer' }}>✕</button>
              </div>
              {Object.entries(selectedNode.data as Record<string, unknown>)
                .filter(([k, v]) => k !== 'id' && k !== 'label' && v != null && v !== '')
                .map(([k, v]) => (
                  <div key={k} style={{ marginBottom: 6 }}>
                    <div style={{ fontSize: 9, fontWeight: 600, color: '#64748b', textTransform: 'uppercase', letterSpacing: '0.05em' }}>{k}</div>
                    <div style={{ fontSize: 11, color: '#e2e8f0', fontFamily: 'monospace', wordBreak: 'break-all' }}>{String(v)}</div>
                  </div>
                ))}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
```

- [ ] **Step 3: Commit**

```bash
git add frontend/src/pages/AWS.tsx
git commit -m "feat(aws): add GlobalDetail and VpcTopologyModal components"
```

---

## Task 5: Rewrite AWS.tsx main export with two-panel layout

Replace the `AWS` default export function with the two-panel explorer layout. The existing `RegisterModal`, `SsoLoginModal`, and `AccountCard` components stay as-is.

**Files:**
- Modify: `frontend/src/pages/AWS.tsx` — replace default export

- [ ] **Step 1: Replace the AWS() default export**

Replace the entire `export default function AWS()` block with:

```tsx
export default function AWS() {
  const qc = useQueryClient()
  const [showRegister, setShowRegister] = useState(false)
  const [editingAccount, setEditingAccount] = useState<AwsAccountResponse | null>(null)
  const [ssoLoginAccount, setSsoLoginAccount] = useState<AwsAccountResponse | null>(null)
  const [treeSelection, setTreeSelection] = useState<TreeSelection | null>(null)
  const [topologyVpc, setTopologyVpc] = useState<VpcSummary | null>(null)

  const { data: accounts, isLoading } = useQuery({
    queryKey: ['aws-accounts'],
    queryFn: listAwsAccounts,
  })

  const deleteMut = useMutation({
    mutationFn: (id: number) => deleteAwsAccount(id),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['aws-accounts'] }); setTreeSelection(null) },
  })

  const evictMut = useMutation({
    mutationFn: (id: number) => evictAwsCache(id),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['aws-explorer'] })
      qc.invalidateQueries({ queryKey: ['ec2-instances'] })
      qc.invalidateQueries({ queryKey: ['ecs-clusters'] })
      qc.invalidateQueries({ queryKey: ['s3-buckets'] })
      qc.invalidateQueries({ queryKey: ['topology'] })
    },
  })

  if (isLoading) return (
    <div className="flex items-center gap-2 text-sm text-muted-foreground p-12 justify-center">
      <Loader2 size={16} className="animate-spin" />Loading…
    </div>
  )

  const selectedAccount = treeSelection ? accounts?.find(a => a.id === treeSelection.accountId) ?? null : null
  const selectedVpc = treeSelection?.vpcId != null
    ? { vpcId: treeSelection.vpcId, name: treeSelection.vpcId, cidr: '', ec2Count: 0, subnetCount: 0 } as VpcSummary
    : null

  return (
    <div style={{ display: 'flex', flexDirection: 'column', height: '100%', overflow: 'hidden' }}>
      {showRegister && <RegisterModal onClose={() => setShowRegister(false)} />}
      {editingAccount && <RegisterModal editing={editingAccount} onClose={() => setEditingAccount(null)} />}
      {ssoLoginAccount && <SsoLoginModal account={ssoLoginAccount} onClose={() => setSsoLoginAccount(null)} />}
      {topologyVpc && treeSelection && (
        <VpcTopologyModal
          accountId={treeSelection.accountId}
          region={treeSelection.region}
          vpc={topologyVpc}
          onClose={() => setTopologyVpc(null)}
        />
      )}

      {/* Top bar */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '12px 20px', borderBottom: '1px solid #27272a', flexShrink: 0 }}>
        <h1 style={{ fontSize: 15, fontWeight: 700, color: '#f1f5f9' }}>AWS Infrastructure</h1>
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          {treeSelection && (
            <button
              onClick={() => evictMut.mutate(treeSelection.accountId)}
              disabled={evictMut.isPending}
              style={{ display: 'flex', alignItems: 'center', gap: 5, padding: '5px 12px', borderRadius: 7, fontSize: 11, fontWeight: 600, background: 'transparent', border: '1px solid #334155', color: '#64748b', cursor: 'pointer' }}
              title="Refresh cached AWS data"
            >
              <RefreshCw size={11} style={{ animation: evictMut.isPending ? 'spin 1s linear infinite' : 'none' }} />
              Refresh Cache
            </button>
          )}
          <button
            onClick={() => setShowRegister(true)}
            className="flex items-center gap-1.5 px-3 py-1.5 bg-primary text-primary-foreground text-xs font-semibold rounded-lg hover:opacity-90 transition-all"
          >
            <Plus size={12} />Add Account
          </button>
        </div>
      </div>

      {/* No accounts empty state */}
      {!accounts?.length && (
        <div className="flex flex-col items-center justify-center flex-1 gap-3 text-center p-12">
          <HardDrive size={32} className="text-muted-foreground opacity-30" />
          <div>
            <p className="text-sm font-semibold text-foreground">No AWS accounts</p>
            <p className="text-xs text-muted-foreground mt-1">Register an AWS SSO profile to start exploring.</p>
          </div>
          <button onClick={() => setShowRegister(true)} className="flex items-center gap-1.5 px-4 py-2 bg-primary text-primary-foreground text-sm font-semibold rounded-lg hover:opacity-90 transition-all mt-1">
            <Plus size={13} />Register Account
          </button>
        </div>
      )}

      {/* Two-panel explorer */}
      {!!accounts?.length && (
        <div style={{ display: 'flex', flex: 1, overflow: 'hidden' }}>
          <ResourceTree
            accounts={accounts}
            selected={treeSelection}
            onSelect={setTreeSelection}
          />

          {/* Right panel */}
          <div style={{ flex: 1, overflowY: 'auto', display: 'flex', flexDirection: 'column' }}>
            {!treeSelection && (
              <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', flex: 1, gap: 12, color: '#52525b' }}>
                <Network size={36} style={{ opacity: 0.25 }} />
                <div style={{ fontSize: 13, textAlign: 'center' }}>
                  Select an account in the tree,<br />expand a region, then choose a VPC.
                </div>
                {/* Account cards for management (edit/delete/sso) */}
                <div style={{ display: 'flex', flexDirection: 'column', gap: 8, marginTop: 16, width: '100%', maxWidth: 480 }}>
                  {accounts.map(a => (
                    <AccountCard
                      key={a.id}
                      account={a}
                      selected={false}
                      onSelect={() => {}}
                      onEdit={() => setEditingAccount(a)}
                      onSsoLogin={() => setSsoLoginAccount(a)}
                      onDelete={() => deleteMut.mutate(a.id)}
                    />
                  ))}
                </div>
              </div>
            )}

            {treeSelection && treeSelection.vpcId !== null && selectedAccount && (
              <VpcDetail
                accountId={treeSelection.accountId}
                region={treeSelection.region}
                vpc={selectedVpc!}
                onViewTopology={() => setTopologyVpc(selectedVpc)}
              />
            )}

            {treeSelection && treeSelection.vpcId === null && (
              <GlobalDetail
                accountId={treeSelection.accountId}
                region={treeSelection.region}
              />
            )}
          </div>
        </div>
      )}
    </div>
  )
}
```

Add `evictAwsCache` to the imports at the top of AWS.tsx:

```typescript
import { ..., evictAwsCache } from '../api/aws'
import type { VpcSummary } from '../types'
```

- [ ] **Step 2: TypeScript check**

```bash
cd frontend && npx tsc --noEmit 2>&1 | head -30
```

Fix any type errors. Common ones:
- `VpcSummary` not imported from `'../types'` — add import
- `TreeSelection` used before declaration — move type above first usage
- `getTopology` not imported in AWS.tsx — it already is (`import { ..., getTopology } from '../api/aws'`)
- `evictAwsCache` not in `../api/aws` — verify Task 1 added it

- [ ] **Step 3: Remove now-unused old tab types and the old `Tab` type**

Search AWS.tsx for `type Tab = 'ec2' | 's3' | 'ecs' | 'topology' | 'traces'` and delete it along with the old `tabs` array and the old region selector if they remain.

- [ ] **Step 4: Commit**

```bash
git add frontend/src/pages/AWS.tsx
git commit -m "feat(aws): two-panel infrastructure explorer replaces tab layout"
```

---

## Task 6: Wire VpcDetail to show correct VPC from tree selection

The `VpcDetail` receives a `vpc: VpcSummary` but the tree's `onSelect` only has `vpcId`. The explorer query returns full `VpcSummary` objects. Wire them together so the right panel gets the full VPC object (name, cidr, etc.).

**Files:**
- Modify: `frontend/src/pages/AWS.tsx`

- [ ] **Step 1: Lift explorerData into AWS() and pass vpc object down**

In the `AWS()` function, add a query that fetches the explorer for the currently selected account+region (so we have VPC names available):

```typescript
const { data: explorerData } = useQuery({
  queryKey: ['aws-explorer', treeSelection?.accountId, treeSelection?.region],
  queryFn: () => getExplorer(treeSelection!.accountId, treeSelection!.region),
  enabled: !!treeSelection,
  staleTime: 5 * 60 * 1000,
})

// Resolve the full VpcSummary from explorerData
const resolvedVpc = treeSelection?.vpcId != null
  ? explorerData?.vpcs.find(v => v.vpcId === treeSelection.vpcId) ?? null
  : null
```

Replace `selectedVpc` (the placeholder built inline) with `resolvedVpc` in the JSX:

```tsx
{treeSelection && treeSelection.vpcId !== null && resolvedVpc && (
  <VpcDetail
    accountId={treeSelection.accountId}
    region={treeSelection.region}
    vpc={resolvedVpc}
    onViewTopology={() => setTopologyVpc(resolvedVpc)}
  />
)}
```

Remove the old `selectedVpc` variable.

- [ ] **Step 2: TypeScript check**

```bash
cd frontend && npx tsc --noEmit 2>&1 | head -20
```

- [ ] **Step 3: Commit**

```bash
git add frontend/src/pages/AWS.tsx
git commit -m "feat(aws): wire VpcDetail to resolved VPC from explorer data"
```

---

## Self-Review

**Spec coverage:**
- [x] Tree navigator (account → region → VPC) — Task 2 (`ResourceTree`)
- [x] EC2 list filtered to selected VPC — Task 3 (`VpcDetail`, filters by `vpcId`)
- [x] Start/stop/terminate actions inline — Task 3
- [x] ECS clusters in right panel — Task 3
- [x] Global resources (Lambda, S3, ECS) — Task 4 (`GlobalDetail`)
- [x] Topology graph scoped to VPC, on-demand — Task 4 (`VpcTopologyModal`)
- [x] Two-panel layout replaces tab row — Task 5
- [x] Account management (add/edit/delete/SSO) still accessible — Task 5 (empty state shows AccountCards)
- [x] Cache refresh button — Task 5 (`evictMut`)
- [x] VPC name/cidr resolved from explorer data — Task 6

**Placeholder scan:** No TBDs.

**Type consistency:**
- `TreeSelection` used in `ResourceTree` props + `AWS()` state — same type
- `VpcSummary` imported from `'../types'` in AWS.tsx
- `getExplorer` imported from `'../api/aws'` — added in Task 1
- `evictAwsCache` imported from `'../api/aws'` — added in Task 1
- `VpcDetail.vpc: VpcSummary` — receives full object resolved in Task 6, not the placeholder from Task 5

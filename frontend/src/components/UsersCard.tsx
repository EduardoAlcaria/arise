import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Users } from 'lucide-react'
import { changeRole, createUser, getMe, getUsers, type Role } from '../api/users'
import ErrorBanner, { errorMessage } from './ErrorBanner'

const EMPTY = { name: '', email: '', password: '' }

/** Account management; renders nothing for anyone who is not an administrator. */
export default function UsersCard() {
  const qc = useQueryClient()
  const [form, setForm] = useState(EMPTY)
  const { data: me } = useQuery({ queryKey: ['me'], queryFn: getMe })
  const isAdmin = me?.role === 'ADMIN'
  const { data: users } = useQuery({ queryKey: ['users'], queryFn: getUsers, enabled: isAdmin })
  const refresh = () => qc.invalidateQueries({ queryKey: ['users'] })
  const create = useMutation({ mutationFn: createUser, onSuccess: () => { setForm(EMPTY); refresh() } })
  const setRole = useMutation({
    mutationFn: ({ id, role }: { id: number; role: Role }) => changeRole(id, role),
    onSuccess: refresh,
  })

  if (!isAdmin) return null
  const error = create.error ?? setRole.error

  return (
    <div className="bg-card border border-border rounded-xl overflow-hidden">
      <div className="px-5 py-4 border-b border-border flex items-center gap-3">
        <div className="w-8 h-8 rounded-lg bg-muted flex items-center justify-center shrink-0">
          <Users size={15} className="text-foreground" />
        </div>
        <div>
          <p className="text-sm font-semibold text-foreground">Accounts</p>
          <p className="text-xs text-muted-foreground">Administrators can manage every machine and deployment</p>
        </div>
      </div>
      <div className="px-5 py-5 flex flex-col gap-4">
        <ul className="divide-y divide-border">
          {users?.map(u => (
            <li key={u.id} className="flex items-center gap-3 py-2">
              <div className="min-w-0 flex-1">
                <p className="text-sm text-foreground truncate">{u.name}</p>
                <p className="text-xs text-muted-foreground truncate">{u.email}</p>
              </div>
              <select
                aria-label={`Role of ${u.name}`}
                className="input-field"
                style={{ width: '150px' }}
                value={u.role}
                disabled={setRole.isPending}
                onChange={e => setRole.mutate({ id: u.id, role: e.target.value as Role })}
              >
                <option value="USER">User</option>
                <option value="ADMIN">Administrator</option>
              </select>
            </li>
          ))}
        </ul>
        <form className="grid grid-cols-1 sm:grid-cols-3 gap-2" onSubmit={e => { e.preventDefault(); create.mutate(form) }}>
          <input aria-label="Name" className="input-field" placeholder="Name" required value={form.name} onChange={e => setForm({ ...form, name: e.target.value })} />
          <input aria-label="Email" className="input-field" type="email" placeholder="Email" required value={form.email} onChange={e => setForm({ ...form, email: e.target.value })} />
          <input aria-label="Password" className="input-field" type="password" placeholder="Password" required minLength={6} autoComplete="new-password" value={form.password} onChange={e => setForm({ ...form, password: e.target.value })} />
          <button disabled={create.isPending} className="sm:col-start-3 py-2 bg-primary text-primary-foreground text-sm font-semibold rounded-lg hover:opacity-90 disabled:opacity-50 transition-all">Add account</button>
        </form>
        {error && <ErrorBanner message={errorMessage(error, 'Could not save the account')} />}
      </div>
    </div>
  )
}

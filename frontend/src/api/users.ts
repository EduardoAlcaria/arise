import client from './client'

export type Role = 'USER' | 'ADMIN'
export interface Account { id: number; name: string; email: string; role: Role; createdAt: string }

export const getMe = () => client.get<Account>('/users/me').then(r => r.data)
export const getUsers = () => client.get<Account[]>('/users').then(r => r.data)
export const createUser = (data: { name: string; email: string; password: string }) =>
  client.post<Account>('/users', data).then(r => r.data)
export const changeRole = (id: number, role: Role) =>
  client.put<Account>(`/users/${id}/role`, { role }).then(r => r.data)

import client from './client'
import type { AuthResponse } from '../types'

export const register = (data: { name: string; email: string; password: string }) =>
  client.post<AuthResponse>('/auth/register', data).then((r) => r.data)

export const login = (data: { email: string; password: string }) =>
  client.post<AuthResponse>('/auth/login', data).then((r) => r.data)

export const getAuthStatus = () =>
  client.get<{ registrationOpen: boolean }>('/auth/status').then((r) => r.data)

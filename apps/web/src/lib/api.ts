import type { Session } from './types'

const API_URL = import.meta.env.VITE_API_URL || 'http://localhost:8080/v1'

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(`${API_URL}${path}`, { ...init, headers: { 'Content-Type': 'application/json', ...init?.headers } })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    throw new Error(body?.error?.detail || body?.error?.title || 'Something went wrong')
  }
  return response.status === 204 ? undefined as T : response.json()
}

export const api = {
  createRoom: (name: string, displayName: string) => request<Session>('/rooms', { method: 'POST', body: JSON.stringify({ name, displayName }) }),
  joinRoom: (roomId: string, displayName: string, inviteToken: string) => request<Session>(`/rooms/${roomId}/join`, { method: 'POST', body: JSON.stringify({ displayName, inviteToken }) }),
  heartbeat: (session: Session) => request<void>(`/rooms/${session.room.id}/heartbeat`, { method: 'POST', headers: { Authorization: `Bearer ${session.sessionToken}` } }),
  lock: (session: Session, locked: boolean) => request<{ locked: boolean }>(`/rooms/${session.room.id}/lock`, { method: 'POST', headers: { Authorization: `Bearer ${session.sessionToken}` }, body: JSON.stringify({ locked }) }),
  end: (session: Session) => request<void>(`/rooms/${session.room.id}/end`, { method: 'POST', headers: { Authorization: `Bearer ${session.sessionToken}` } }),
}

export const saveSession = (session: Session) => sessionStorage.setItem(`session:${session.room.id}`, JSON.stringify(session))
export const getSession = (roomId: string): Session | null => { try { return JSON.parse(sessionStorage.getItem(`session:${roomId}`) || 'null') } catch { return null } }

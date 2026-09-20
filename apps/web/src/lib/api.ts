import type { Session } from './types'

const configuredURL = (import.meta.env.VITE_API_URL || 'http://localhost:8080').replace(/\/$/, '')
const API_URL = configuredURL.endsWith('/v1') ? configuredURL : `${configuredURL}/v1`

export class ApiError extends Error {
  status: number
  constructor(message: string, status: number) { super(message); this.name = 'ApiError'; this.status = status }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(`${API_URL}${path}`, { ...init, headers: { 'Content-Type': 'application/json', ...init?.headers } })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    throw new ApiError(body?.error?.detail || body?.error?.title || 'Something went wrong', response.status)
  }
  return response.status === 204 ? undefined as T : response.json()
}

export const api = {
  createRoom: (name: string, displayName: string) => request<Session>('/rooms', { method: 'POST', body: JSON.stringify({ name, displayName }) }),
  joinRoom: (roomId: string, displayName: string, inviteToken: string) => request<Session>(`/rooms/${roomId}/join`, { method: 'POST', body: JSON.stringify({ displayName, inviteToken }) }),
  heartbeat: (session: Session) => request<void>(`/rooms/${session.room.id}/heartbeat`, { method: 'POST', headers: { Authorization: `Bearer ${session.sessionToken}` } }),
  lock: (session: Session, locked: boolean) => request<{ locked: boolean }>(`/rooms/${session.room.id}/lock`, { method: 'POST', headers: { Authorization: `Bearer ${session.sessionToken}` }, body: JSON.stringify({ locked }) }),
  end: (session: Session, keepalive = false) => request<void>(`/rooms/${session.room.id}/end`, { method: 'POST', keepalive, headers: { Authorization: `Bearer ${session.sessionToken}` } }),
  claimPresenter: (session: Session) => request<{ presenterId: string }>(`/rooms/${session.room.id}/presenter/claim`, { method: 'POST', headers: { Authorization: `Bearer ${session.sessionToken}` } }),
  releasePresenter: (session: Session) => request<void>(`/rooms/${session.room.id}/presenter/release`, { method: 'POST', headers: { Authorization: `Bearer ${session.sessionToken}` } }),
  removeParticipant: (session: Session, participantId: string) => request<void>(`/rooms/${session.room.id}/participants/${participantId}/remove`, { method: 'POST', headers: { Authorization: `Bearer ${session.sessionToken}` } }),
  liveKitToken: (session: Session) => request<{ url: string; token: string }>(`/rooms/${session.room.id}/livekit-token`, { method: 'POST', headers: { Authorization: `Bearer ${session.sessionToken}` } }),
}

export const saveSession = (session: Session) => sessionStorage.setItem(`session:${session.room.id}`, JSON.stringify(session))
export const getSession = (roomId: string): Session | null => { try { return JSON.parse(sessionStorage.getItem(`session:${roomId}`) || 'null') } catch { return null } }

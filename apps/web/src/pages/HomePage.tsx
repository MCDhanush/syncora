import { useMemo, useState } from 'react'
import type { FormEvent } from 'react'
import { ArrowRight, MonitorUp, Users, Volume2 } from 'lucide-react'
import { useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { api, saveSession } from '../lib/api'

export function HomePage() {
  const { roomId } = useParams(); const [params] = useSearchParams(); const navigate = useNavigate()
  const invite = useMemo(() => params.get('invite') || '', [params])
  const [displayName, setDisplayName] = useState(''); const [roomName, setRoomName] = useState('Movie night')
  const [busy, setBusy] = useState(false); const [error, setError] = useState('')
  async function submit(event: FormEvent) {
    event.preventDefault(); setBusy(true); setError('')
    try { const session = roomId ? await api.joinRoom(roomId, displayName, invite) : await api.createRoom(roomName, displayName); saveSession(session); navigate(`/room/${session.room.id}`) }
    catch (e) { setError(e instanceof Error ? e.message : 'Unable to continue') } finally { setBusy(false) }
  }
  return <main className="landing">
    <nav className="nav"><a href="/" className="brand"><img className="brand-logo" src="/syncora-logo.svg" alt="" /> Syncora</a><span className="status-dot">Watch together, anywhere</span></nav>
    <section className="hero-section">
      <div className="eyebrow">YOUR ROOM. YOUR PEOPLE.</div>
      <h1>Watch anything.<br /><span>Together.</span></h1>
      <p className="hero-copy">Share your screen, talk, and stay close—wherever everyone happens to be.</p>
      <form className="start-card" onSubmit={submit}>
        <div className="form-title">{roomId ? 'Join the room' : 'Start a room'}</div>
        {!roomId && <label>Room name<input value={roomName} onChange={e => setRoomName(e.target.value)} maxLength={60} required placeholder="Friday film club" /></label>}
        <label>Your name<input value={displayName} onChange={e => setDisplayName(e.target.value)} maxLength={40} required autoFocus placeholder="What should we call you?" /></label>
        {roomId && !invite && <div className="error">This invite link is incomplete.</div>}
        {error && <div className="error" role="alert">{error}</div>}
        <button className="primary" disabled={busy || (!!roomId && !invite)}>{busy ? 'Opening…' : roomId ? 'Join room' : 'Create room'} <ArrowRight size={18} /></button>
        <small>No account needed. Rooms expire automatically.</small>
      </form>
    </section>
    <section className="features"><article><MonitorUp /><b>Share in one click</b><p>A tab, a window, or your whole screen.</p></article><article><Volume2 /><b>Talk naturally</b><p>Clear voice while you watch together.</p></article><article><Users /><b>Bring the group</b><p>Designed for private rooms of up to 25.</p></article></section>
  </main>
}

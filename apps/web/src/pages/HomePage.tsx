import { useMemo, useState } from 'react'
import type { FormEvent } from 'react'
import { ArrowRight, MonitorUp, Users, Volume2 } from 'lucide-react'
import { useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { api, saveSession } from '../lib/api'

export function HomePage() {
  const { roomId } = useParams(); const [params] = useSearchParams(); const navigate = useNavigate()
  const invite = useMemo(() => params.get('invite') || '', [params])
  const [displayName, setDisplayName] = useState(''); const [roomName, setRoomName] = useState('Movie night')
  const [manualJoin, setManualJoin] = useState(false); const [roomCode, setRoomCode] = useState('')
  const [busy, setBusy] = useState(false); const [error, setError] = useState('')
  const joining = Boolean(roomId) || manualJoin
  function parseRoomCode(value: string) {
    const entered = value.trim()
    if (/^https?:\/\//i.test(entered)) {
      const url = new URL(entered); const parts = url.pathname.split('/').filter(Boolean)
      const joinIndex = parts.indexOf('join'); const id = joinIndex >= 0 ? parts[joinIndex + 1] : ''
      return { id, token: url.searchParams.get('invite') || '' }
    }
    const separator = entered.indexOf(':')
    return separator > 0 ? { id: entered.slice(0, separator).trim(), token: entered.slice(separator + 1).trim() } : { id: '', token: '' }
  }
  async function submit(event: FormEvent) {
    event.preventDefault(); setBusy(true); setError('')
    try {
      let session
      if (roomId) session = await api.joinRoom(roomId, displayName, invite)
      else if (manualJoin) {
        const code = parseRoomCode(roomCode)
        if (!code.id || !code.token) throw new Error('Enter the complete room code or invite link')
        session = await api.joinRoom(code.id, displayName, code.token)
      } else session = await api.createRoom(roomName, displayName)
      saveSession(session); navigate(`/room/${session.room.id}`)
    }
    catch (e) { setError(e instanceof Error ? e.message : 'Unable to continue') } finally { setBusy(false) }
  }
  return <main className="landing">
    <nav className="nav"><a href="/" className="brand"><img className="brand-logo" src="/syncora-logo.svg" alt="" /> Syncora</a><span className="status-dot">Watch together, anywhere</span></nav>
    <section className="hero-section">
      <div className="eyebrow">YOUR ROOM. YOUR PEOPLE.</div>
      <h1>Watch anything.<br /><span>Together.</span></h1>
      <p className="hero-copy">Share your screen, talk, and stay close—wherever everyone happens to be.</p>
      <form className="start-card" onSubmit={submit}>
        <div className="form-title">{joining ? 'Join the room' : 'Start a room'}</div>
        {!joining && <label>Room name<input value={roomName} onChange={e => setRoomName(e.target.value)} maxLength={60} required placeholder="Friday film club" /></label>}
        {manualJoin && <label>Room code or invite link<input value={roomCode} onChange={e => setRoomCode(e.target.value)} required autoCapitalize="none" autoCorrect="off" spellCheck={false} placeholder="Paste the room code" /></label>}
        <label>Your name<input value={displayName} onChange={e => setDisplayName(e.target.value)} maxLength={40} required autoFocus placeholder="What should we call you?" /></label>
        {roomId && !invite && <div className="error">This invite link is incomplete.</div>}
        {error && <div className="error" role="alert">{error}</div>}
        <button className="primary" disabled={busy || (!!roomId && !invite)}>{busy ? 'Opening…' : joining ? 'Join room' : 'Create room'} <ArrowRight size={18} /></button>
        {!roomId && <button type="button" className="mode-switch" onClick={() => { setManualJoin(value => !value); setError('') }}>{manualJoin ? 'Create a new room' : 'Join with a room code'}</button>}
        <small>No account needed. Rooms expire automatically.</small>
      </form>
    </section>
    <section className="features"><article><MonitorUp /><b>Share in one click</b><p>A tab, a window, or your whole screen.</p></article><article><Volume2 /><b>Talk naturally</b><p>Clear voice while you watch together.</p></article><article><Users /><b>Bring the group</b><p>Designed for private rooms of up to 25.</p></article></section>
  </main>
}

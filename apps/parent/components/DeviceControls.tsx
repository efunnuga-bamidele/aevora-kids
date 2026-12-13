"use client";
import { useActionState, useEffect, useState, useTransition } from "react";
import { offlineCode, removeDevice, sendCommand, setOwnerStatus, smsCode } from "@/app/(app)/devices/actions";
import { SMS_CHOICES, SMS_LABELS } from "@/lib/devices";

export function CommandPanel({ deviceId, deviceName }: { deviceId: string; deviceName: string }) {
  const [state, action, pending] = useActionState(sendCommand, { seq: 0 });
  // In-page confirmation: Novrin Parent's WebView shows no window.confirm dialogs, so a
  // window.confirm there returns false and the command was silently never sent.
  const [confirming, setConfirming] = useState<string | null>(null);
  const form = (kind: string, label: string, opts: { fields?: Record<string, string>; confirmText?: string; input?: React.ReactNode; secondary?: boolean } = {}) => {
    const btnClass = opts.secondary ? "btn secondary" : "btn";
    if (opts.confirmText && confirming !== kind) {
      return <button type="button" className={btnClass} disabled={pending} onClick={() => setConfirming(kind)}>{label}</button>;
    }
    return (
      <form action={action} className="inline" onSubmit={() => setConfirming(null)}>
        <input type="hidden" name="device_id" value={deviceId} />
        <input type="hidden" name="kind" value={kind} />
        {Object.entries(opts.fields ?? {}).map(([k, v]) => <input key={k} type="hidden" name={k} value={v} />)}
        {opts.input}
        {opts.confirmText ? (
          <>
            <p>{opts.confirmText}</p>
            <button className={btnClass} disabled={pending}>Yes, {label.toLowerCase()}</button>
            <button type="button" className="btn secondary" disabled={pending} onClick={() => setConfirming(null)}>Cancel</button>
          </>
        ) : (
          <button className={btnClass} disabled={pending}>{label}</button>
        )}
      </form>
    );
  };
  return (
    <section className="card" aria-labelledby="controls-title">
      <h2 id="controls-title">Controls</h2>
      <div className="panel-section">
        <h3>Lock &amp; unlock</h3>
        <div className="split">
          {form("lock", "Lock", { confirmText: `Lock ${deviceName} now? The child will not be able to use it until you unlock it.` })}
          {form("unlock", "Unlock", { secondary: true })}
          {form("apply_rules", "Refresh rules", { secondary: true })}
        </div>
      </div>
      <div className="panel-section">
        <h3>Bedtime</h3>
        <div className="split">
          {form("bedtime", "Bedtime on", { fields: { on: "true" }, secondary: true })}
          {form("bedtime", "Bedtime off", { fields: { on: "false" }, secondary: true })}
        </div>
      </div>
      <div className="panel-section">
        <h3>Extra time</h3>
        {form("bonus", "Give bonus", {
          input: <label className="choice">Minutes <input type="number" name="minutes" min={1} max={240} defaultValue={30} required inputMode="numeric" /></label>,
        })}
      </div>
      <div className="panel-section">
        <h3>Data</h3>
        <div className="split">
          {form("data", "Data on", { fields: { mode: "on" }, secondary: true })}
          {form("data", "Data off", { fields: { mode: "off" }, secondary: true })}
        </div>
        {form("data", "Add data", {
          fields: { mode: "add" },
          input: <label className="choice">MB <input type="number" name="mb" min={1} max={2048} defaultValue={100} required inputMode="numeric" /></label>,
        })}
      </div>
      <p aria-live="polite" className={state.error ? "error" : "muted"}>{state.error ?? state.message ?? ""}</p>
    </section>
  );
}

/** Starts or ends setup mode on an Android phone (DEVICE_SYNC.md section 4, kind setup_mode). */
export function SetupModePanel({ deviceId }: { deviceId: string }) {
  const [state, action, pending] = useActionState(sendCommand, { seq: 0 });
  const form = (minutes: number, label: string, secondary: boolean) => (
    <form action={action} className="inline">
      <input type="hidden" name="device_id" value={deviceId} />
      <input type="hidden" name="kind" value="setup_mode" />
      <input type="hidden" name="minutes" value={String(minutes)} />
      <button className={secondary ? "btn secondary" : "btn"} disabled={pending}>{label}</button>
    </form>
  );
  return (
    <div className="panel-section">
      <h3>Setup mode</h3>
      <p className="muted">Lets this phone add accounts (Google, Mi) and use USB debugging. Turns itself off after the time you choose.</p>
      <div className="split">
        {form(60, "Allow for 1 hour", false)}
        {form(0, "End setup mode", true)}
      </div>
      <p aria-live="polite" className={state.error ? "error" : "muted"}>{state.error ?? state.message ?? ""}</p>
    </div>
  );
}

/** Sends a locate command (DEVICE_SYNC.md section 4): the Android phone reports where it is, once. */
export function LocateButton({ deviceId }: { deviceId: string }) {
  const [state, action, pending] = useActionState(sendCommand, { seq: 0 });
  return (
    <form action={action} className="btns">
      <input type="hidden" name="device_id" value={deviceId} />
      <input type="hidden" name="kind" value="locate" />
      <button className="btn secondary" disabled={pending}>{pending ? "Sending…" : "Locate"}</button>
      <p aria-live="polite" className={state.error ? "error" : "muted"}>{state.error ?? state.message ?? ""}</p>
    </form>
  );
}

/** The full SMS text to send from the parent's phone when the device has no internet. */
export function SmsPanel({ deviceId }: { deviceId: string }) {
  const [state, action, pending] = useActionState(smsCode, {});
  const [choice, setChoice] = useState<string>("LOCK");
  const needsAmount = choice === "BONUS" || choice === "DATA_ADD";
  return (
    <form action={action} className="panel-section">
      <h3>SMS code</h3>
      <p className="muted">No internet on the device? Send this text message to its SIM from your registered number. Each code works once.</p>
      <input type="hidden" name="device_id" value={deviceId} />
      <label htmlFor="choice">Command</label>
      <select id="choice" name="choice" value={choice} onChange={(e) => setChoice(e.target.value)}>
        {SMS_CHOICES.map((c) => <option key={c} value={c}>{SMS_LABELS[c]}</option>)}
      </select>
      {needsAmount && (
        <>
          <label htmlFor="amount">{choice === "BONUS" ? "Minutes (1–240)" : "MB (1–2048)"}</label>
          <input id="amount" name="amount" type="number" inputMode="numeric" min={1} max={choice === "BONUS" ? 240 : 2048} required />
        </>
      )}
      <div className="btns"><button className="btn" disabled={pending}>{pending ? "Making code…" : "Get SMS code"}</button></div>
      {state.error && <p className="error">{state.error}</p>}
      {state.text && <><p className="muted">Send exactly:</p><pre className="cmd">{state.text}</pre></>}
    </form>
  );
}

/** The current offline unlock code (TOTP), refreshed every 30 seconds while shown. */
export function OfflineCode({ deviceId }: { deviceId: string }) {
  const [shown, setShown] = useState(false);
  const [code, setCode] = useState<{ code?: string; until?: number; error?: string }>({});  // until: browser-clock time
  const [now, setNow] = useState(0);

  useEffect(() => {
    if (!shown) return;
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout>;
    const load = async () => {
      const r = await offlineCode(deviceId);
      if (cancelled) return;
      const until = r.msLeft !== undefined ? Date.now() + r.msLeft : undefined;
      setCode({ code: r.code, error: r.error, until });
      if (r.msLeft !== undefined) timer = setTimeout(load, Math.max(500, r.msLeft + 250));
    };
    load();
    const tick = setInterval(() => setNow(Date.now()), 1000);
    return () => { cancelled = true; clearTimeout(timer); clearInterval(tick); };
  }, [shown, deviceId]);

  const secs = code.until && now ? Math.max(0, Math.ceil((code.until - now) / 1000)) : null;
  return (
    <div className="panel-section">
      <h3>Offline unlock code</h3>
      <p className="muted">Type this on the device&apos;s lock screen when it cannot reach the internet. It changes every 30 seconds.</p>
      {shown ? (
        <>
          {code.error ? <p className="error">{code.error}</p> : <p className="code" aria-live="polite">{code.code ?? "……"}</p>}
          {secs !== null && <p className="muted">New code in {secs} s</p>}
          <button className="btn secondary" onClick={() => { setShown(false); setCode({}); }}>Hide code</button>
        </>
      ) : (
        <button className="btn secondary" onClick={() => setShown(true)}>Show code</button>
      )}
    </div>
  );
}

/** Mark lost / retire / remove. Remove asks twice: the button, then a confirm. */
/** Sends a release command (DEVICE_SYNC.md section 4): the Android phone lifts every limit and lets go of Novrin Kids. */
function ReleasePhone({ deviceId }: { deviceId: string }) {
  const [state, action, pending] = useActionState(sendCommand, { seq: 0 });
  const [confirming, setConfirming] = useState(false);
  const sent = state.seq > 0 && !state.error;
  return (
    <div className="danger-zone">
      <h3>Remove Novrin from this phone</h3>
      <p className={confirming ? undefined : "muted"}>The phone goes back to normal: all limits are lifted and Novrin Kids can then be uninstalled. Use this for a test phone or a phone you&apos;re passing on. The phone must be online to receive it.</p>
      {sent ? (
        <p className="notice" role="status">Sent. When the phone next connects it lifts all limits and lets go of Novrin Kids. Then uninstall Novrin Kids from the phone&apos;s Settings and remove the device here.</p>
      ) : confirming ? (
        <form action={action} className="btns">
          <input type="hidden" name="device_id" value={deviceId} />
          <input type="hidden" name="kind" value="release" />
          <button className="btn danger" disabled={pending}>{pending ? "Sending…" : "Yes, remove Novrin"}</button>
          <button type="button" className="btn secondary" disabled={pending} onClick={() => setConfirming(false)}>Keep Novrin</button>
        </form>
      ) : (
        <button className="btn danger-outline" onClick={() => setConfirming(true)}>Remove Novrin from this phone</button>
      )}
      {state.error && <p className="error">{state.error}</p>}
    </div>
  );
}

/** canRelease: an active Android phone, the only kind that takes a release command. */
export function OwnerActions({ deviceId, status, canRelease = false }: { deviceId: string; status: string; canRelease?: boolean }) {
  const [pending, start] = useTransition();
  const [error, setError] = useState<string>();
  const [removing, setRemoving] = useState(false);
  // In-page confirmation (window.confirm is not shown in Novrin Parent's WebView).
  const [asking, setAsking] = useState<{ to: "lost" | "retired"; question: string } | null>(null);
  const act = (to: "lost" | "retired", question: string) => setAsking({ to, question });
  const confirmAct = (to: "lost" | "retired") => {
    setAsking(null);
    start(async () => setError((await setOwnerStatus(deviceId, to)).error));
  };
  const remove = () => start(async () => {
    const r = await removeDevice(deviceId);  // on success the server redirects away
    if (r?.error) { setError(r.error); setRemoving(false); }
  });
  return (
    <section className="card" aria-labelledby="owner-title">
      <h3 id="owner-title">Lost or replaced?</h3>
      {status !== "retired" && <div className="btns">
        {status !== "lost" && (
          <button className="btn secondary" disabled={pending} onClick={() => act("lost", "Mark this device as lost? Lock it too if you can.")}>Mark lost</button>
        )}
        <button className="btn danger-outline" disabled={pending} onClick={() => act("retired", "Retire this device? It will stop receiving commands. This cannot be undone here.")}>Retire</button>
      </div>}
      {asking && (
        <>
          <p>{asking.question}</p>
          <div className="btns">
            <button className="btn danger" disabled={pending} onClick={() => confirmAct(asking.to)}>{asking.to === "lost" ? "Yes, mark lost" : "Yes, retire"}</button>
            <button className="btn secondary" disabled={pending} onClick={() => setAsking(null)}>Cancel</button>
          </div>
        </>
      )}
      {canRelease && <ReleasePhone deviceId={deviceId} />}
      <div className="danger-zone">
        <h3>Remove device</h3>
        {removing ? (
          <>
            <p>Remove this device from the family? It stops syncing and can&apos;t be controlled from here. If it showed as Protected, the app stays on the phone until the phone is factory reset.</p>
            <div className="btns">
              <button className="btn danger" disabled={pending} onClick={remove}>{pending ? "Removing…" : "Yes, remove it"}</button>
              <button className="btn secondary" disabled={pending} onClick={() => setRemoving(false)}>Keep it</button>
            </div>
          </>
        ) : (
          <>
            <p className="muted">Takes it off your family. It stops syncing and can&apos;t be controlled from here.</p>
            <button className="btn danger-outline" disabled={pending} onClick={() => setRemoving(true)}>Remove device</button>
          </>
        )}
      </div>
      {error && <p className="error">{error}</p>}
    </section>
  );
}

"use client";
import { useActionState, useEffect, useRef, useState, useTransition } from "react";
import { toCanvas } from "qrcode";
import { addDevice, deletePendingDevice, renewCode, type CodeState } from "@/app/(app)/devices/actions";
import { countdown, formatEnrolCode, windowsUserName } from "@/lib/devices";

/** Re-renders every `ms` with the current time. */
function useNow(ms: number) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), ms);
    return () => clearInterval(t);
  }, [ms]);
  return now;
}

/** The "Add a device" form; after a successful submit it shows the code. Give `child` to preset the child (no picker), else `kids` for a picker. */
export function AddDevice({ kids = [], child }: { kids?: { id: string; name: string }[]; child?: { id: string; name: string } }) {
  const [state, formAction, pending] = useActionState(addDevice, {});
  const [open, setOpen] = useState(false);
  const [dismissed, setDismissed] = useState<string>();
  if (state.code && state.deviceId !== dismissed)
    return <EnrolCode key={state.deviceId} initial={state} onDone={() => { setDismissed(state.deviceId); setOpen(false); }} />;
  if (!open) return <button className="btn" onClick={() => setOpen(true)}>{child ? `Add ${child.name}'s phone or laptop` : "Add a device"}</button>;
  return (
    <form action={formAction} className="card">
      <h2>{child ? `Add ${child.name}'s device` : "Add a device"}</h2>
      {child ? <input type="hidden" name="child_id" value={child.id} /> : (
        <>
          <label htmlFor="child_id">Whose device is it?</label>
          <select id="child_id" name="child_id" required defaultValue="">
            <option value="" disabled>Choose a child</option>
            {kids.map((k) => <option key={k.id} value={k.id}>{k.name}</option>)}
          </select>
        </>
      )}
      <fieldset>
        <legend>Type of device</legend>
        <label className="choice"><input type="radio" name="platform" value="android" required defaultChecked /> Android phone or tablet</label>
        <label className="choice"><input type="radio" name="platform" value="windows" /> Windows laptop or PC</label>
      </fieldset>
      {state.error && <p className="error">{state.error}</p>}
      <div className="btns">
        <button className="btn" disabled={pending}>{pending ? "Creating code…" : "Get set-up code"}</button>
        <button type="button" className="btn secondary" onClick={() => setOpen(false)}>Cancel</button>
      </div>
    </form>
  );
}

/** "New code" for a device that is still waiting to be set up. */
export function NewCodeButton({ deviceId }: { deviceId: string }) {
  const [state, setState] = useState<CodeState>({});
  const [pending, start] = useTransition();
  if (state.code) return <EnrolCode key={state.code} initial={state} onDone={() => setState({})} />;
  return (
    <>
      <button className="btn secondary" disabled={pending} onClick={() => start(async () => setState(await renewCode(deviceId)))}>
        {pending ? "Creating code…" : "New code"}
      </button>
      {state.error && <p className="error">{state.error}</p>}
    </>
  );
}

/** Deletes a device that was never set up. Asks in the page first (Novrin Parent's WebView shows no dialogs). */
export function DeletePendingButton({ deviceId }: { deviceId: string }) {
  const [asking, setAsking] = useState(false);
  const [error, setError] = useState<string>();
  const [pending, start] = useTransition();
  const remove = () => start(async () => {
    const r = await deletePendingDevice(deviceId);  // on success the server redirects to the Devices list
    if (r?.error) { setError(r.error); setAsking(false); }
  });
  return (
    <>
      {asking ? (
        <div className="confirm">
          <p>Delete this device? It was never set up, so nothing changes on any phone or laptop. Its setup code stops working.</p>
          <div className="btns">
            <button className="btn danger" disabled={pending} onClick={remove}>{pending ? "Deleting…" : "Yes, delete"}</button>
            <button className="btn secondary" disabled={pending} onClick={() => setAsking(false)}>Keep it</button>
          </div>
        </div>
      ) : (
        <button className="btn danger-outline" onClick={() => setAsking(true)}>Delete</button>
      )}
      {error && <p className="error">{error}</p>}
    </>
  );
}

/** The Android setup QR code, drawn in the browser (no network). The text holds the live code: never log it. */
function SetupQr({ text }: { text: string }) {
  const ref = useRef<HTMLCanvasElement>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    if (ref.current) toCanvas(ref.current, text, { errorCorrectionLevel: "M", width: 288 }).catch(() => setFailed(true));
  }, [text]);
  if (failed) return <p className="error">Could not draw the QR code. Type the code on the phone instead.</p>;
  return <canvas ref={ref} className="qr" role="img" aria-label="Setup QR code. Scan it with the child's phone." />;
}

/** The one-time code with a live countdown and set-up steps for the platform. */
function EnrolCode({ initial, onDone }: { initial: CodeState; onDone: () => void }) {
  const [state, setState] = useState(initial);
  const [pending, start] = useTransition();
  const now = useNow(1000);
  const left = countdown(Date.parse(state.expiresAt ?? ""), now);
  const code = state.code ?? "";

  return (
    <div className="card">
      <h2>Set-up code{state.childName ? ` for ${state.childName}` : ""}</h2>
      <p className="code" aria-live="polite">{formatEnrolCode(code)}</p>
      <p className={left ? "muted" : "error"}>{left ? `Expires in ${left}. Use it once.` : "This code has expired. Get a new one."}</p>
      {state.platform === "windows" ? (
        <ol>
          <li>On the laptop, sign in to your own administrator account.</li>
          <li>Open PowerShell as Administrator in the Novrin folder and run:
            <pre className="cmd">{`.\\install.ps1 -ChildUser ${windowsUserName(state.childName ?? "")} -EnrolCode ${code}`}</pre>
            Change <code>{windowsUserName(state.childName ?? "")}</code> if the child&apos;s Windows account has another name.
          </li>
        </ol>
      ) : state.qrPayload ? (
        <div className="qr-setup">
          {left && <SetupQr text={state.qrPayload} />}
          <ol>
            <li>Factory-reset the phone.</li>
            <li>At the Welcome screen, tap the same spot 6 times.</li>
            <li>Connect to Wi-Fi when asked.</li>
            <li>Scan this code with the phone.</li>
          </ol>
        </div>
      ) : (
        <>
          <p className="error">The phone app has not been published yet.</p>
          <p>If Novrin Kids is already on the phone, open it and type this code under <strong>Enter setup code</strong>.</p>
        </>
      )}
      {state.error && <p className="error">{state.error}</p>}
      <div className="btns">
        <button className="btn secondary" disabled={pending}
          onClick={() => start(async () => { const r = await renewCode(state.deviceId ?? ""); setState(r.code ? r : { ...state, error: r.error }); })}>
          {pending ? "Creating code…" : "New code"}
        </button>
        <button className="btn secondary" onClick={onDone}>Done</button>
      </div>
    </div>
  );
}

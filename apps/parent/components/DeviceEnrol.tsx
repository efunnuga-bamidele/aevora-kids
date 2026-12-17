"use client";
import { useActionState, useEffect, useRef, useState, useTransition } from "react";
import { unstable_rethrow, useRouter } from "next/navigation";
import { toCanvas } from "qrcode";
import { addDevice, deletePendingDevice, enrolStatus, renewCode, type CodeState } from "@/app/(app)/devices/actions";
import { OFFLINE_TEXT, codeScreenVisible, expiresIn, formatEnrolCode, windowsInstallLine, singleFlight, windowsUserName } from "@/lib/devices";

/** Re-renders every `ms` with the current time. */
function useNow(ms: number) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), ms);
    return () => clearInterval(t);
  }, [ms]);
  return now;
}

/** A fresh code for a pending device; a lost connection becomes a plain message instead of an error page. */
async function newCode(deviceId: string): Promise<CodeState> {
  try {
    return (await renewCode(deviceId)) ?? {};
  } catch (e) {
    unstable_rethrow(e);  // a redirect (login, onboarding) is not "offline"
    return { error: OFFLINE_TEXT };
  }
}

/** addDevice, with a lost connection turned into a plain message instead of an error page. */
async function addDeviceSafely(prev: CodeState, form: FormData): Promise<CodeState> {
  try {
    return (await addDevice(prev, form)) ?? prev;
  } catch (e) {
    unstable_rethrow(e);  // a redirect (login, onboarding) is not "offline"
    return { error: OFFLINE_TEXT };
  }
}

/** The "Add a device" form; after a successful submit it shows the code. Give `child` to preset the child (no picker), else `kids` for a picker. */
export function AddDevice({ kids = [], child }: { kids?: { id: string; name: string }[]; child?: { id: string; name: string } }) {
  const [state, formAction, pending] = useActionState(addDeviceSafely, {});
  const [open, setOpen] = useState(false);
  const [dismissed, setDismissed] = useState<string>();  // the code the parent closed (a re-used device keeps its id but gets a new code)
  if (codeScreenVisible(state.code, dismissed))
    return <EnrolCode key={state.code} initial={state} onDone={() => { setDismissed(state.code); setOpen(false); }} />;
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
        <button className="btn" disabled={pending}>{pending ? "Making a code…" : "Get set-up code"}</button>
        <button type="button" className="btn secondary" onClick={() => setOpen(false)}>Cancel</button>
      </div>
    </form>
  );
}

/** "Get a new code" for a device that is still waiting to be set up. */
export function NewCodeButton({ deviceId }: { deviceId: string }) {
  const [state, setState] = useState<CodeState>({});
  const [pending, start] = useTransition();
  if (state.code) return <EnrolCode key={state.code} initial={state} onDone={() => setState({})} />;
  return (
    <>
      <button className="btn secondary" disabled={pending} onClick={() => start(async () => setState(await newCode(deviceId)))}>
        {pending ? "Making a code…" : "Get a new code"}
      </button>
      {state.error && <p className="error">{state.error}</p>}
    </>
  );
}

/**
 * Cancels the setup of a device that was never set up (deletes it). Asks in the page first (Novrin Parent's WebView
 * shows no dialogs). Give `childId` to come back to that child's page afterwards instead of the Devices list.
 */
export function DeletePendingButton({ deviceId, childId }: { deviceId: string; childId?: string }) {
  const [asking, setAsking] = useState(false);
  const [error, setError] = useState<string>();
  const [pending, start] = useTransition();
  const remove = () => start(async () => {
    let r: { error?: string } | undefined;
    try {
      r = await deletePendingDevice(deviceId, childId);  // on success the server redirects
    } catch (e) {
      unstable_rethrow(e);  // the success redirect rejects the promise in Next 16
      r = { error: OFFLINE_TEXT };
    }
    if (r?.error) { setError(r.error); setAsking(false); }
  });
  return (
    <>
      {asking ? (
        <div className="confirm">
          <p>Cancel this setup? Nothing changes on any phone or laptop, and its setup code stops working.</p>
          <div className="btns">
            <button className="btn danger" disabled={pending} onClick={remove}>{pending ? "Cancelling…" : "Yes, cancel it"}</button>
            <button className="btn secondary" disabled={pending} onClick={() => setAsking(false)}>Keep it</button>
          </div>
        </div>
      ) : (
        <button className="btn danger-outline" onClick={() => setAsking(true)}>Cancel</button>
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

/** How often the code screen asks whether the device has been linked (one small read each time, only while visible). */
const LINK_POLL_MS = 5_000;

/** Copies text to the clipboard; says so, or asks the parent to copy it by hand where the browser does not allow it. */
function CopyButton({ text }: { text: string }) {
  const [copied, setCopied] = useState<boolean>();
  useEffect(() => {
    if (copied !== true) return;
    const t = setTimeout(() => setCopied(undefined), 3_000);
    return () => clearTimeout(t);
  }, [copied]);
  const copy = async () => {
    try { await navigator.clipboard.writeText(text); setCopied(true); } catch { setCopied(false); }
  };
  return (
    <>
      <button type="button" className="btn secondary small" onClick={copy}>{copied ? "Copied" : "Copy"}</button>
      <span aria-live="polite">
        {copied === true && <span className="muted"> Copied to the clipboard.</span>}
        {copied === false && <p className="muted">Could not copy here. Select the line above and copy it by hand.</p>}
      </span>
    </>
  );
}

/** The one-time code with its expiry, set-up steps for the platform, and "Done" once the device is linked. */
function EnrolCode({ initial, onDone }: { initial: CodeState; onDone: () => void }) {
  const [state, setState] = useState(initial);
  const [linked, setLinked] = useState<"active" | "gone">();
  const [pending, start] = useTransition();
  const router = useRouter();
  const now = useNow(1000);
  const expiresAt = Date.parse(state.expiresAt ?? "");
  const left = expiresIn(expiresAt, now);
  const code = state.code ?? "";
  const deviceId = state.deviceId ?? "";
  const live = left !== null;

  // While the code is live, ask now and then whether the device has used it (one check at a time), and once more when
  // the code expires, so a link made in the last seconds still shows Done. The page's lists refresh when the parent taps OK.
  const wasLive = useRef(live);
  useEffect(() => {
    if (linked) return;
    const poll = singleFlight(
      async () => {
        try { return await enrolStatus(deviceId); } catch { return "unknown" as const; }  // offline: ask again next time
      },
      (s) => { if (s === "active" || s === "gone") setLinked(s); },
    );
    if (wasLive.current && !live) void poll();
    wasLive.current = live;
    if (!live) return;
    const t = setInterval(() => { if (document.visibilityState === "visible") void poll(); }, LINK_POLL_MS);
    return () => clearInterval(t);
  }, [deviceId, linked, live]);
  const finish = () => { if (linked) router.refresh(); onDone(); };

  const getNew = () => start(async () => { const r = await newCode(deviceId); setState(r.code ? r : { ...state, error: r.error }); });

  if (linked === "active") {
    return (
      <div className="card" role="status">
        <h2>Done — this device is linked</h2>
        <p>{state.childName ? `${state.childName}'s` : "The"} {state.platform === "windows" ? "laptop" : "phone"} is now connected to Novrin. It appears in the list below.</p>
        <div className="btns"><button className="btn" onClick={finish}>OK</button></div>
      </div>
    );
  }
  if (linked === "gone") {
    return (
      <div className="card" role="status">
        <p>This setup was cancelled, so the code no longer works.</p>
        <div className="btns"><button className="btn secondary" onClick={finish}>OK</button></div>
      </div>
    );
  }

  const user = windowsUserName(state.childName ?? "");
  const until = Number.isFinite(expiresAt) ? new Date(expiresAt).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" }) : "";
  return (
    <div className="card">
      <h2>Set-up code{state.childName ? ` for ${state.childName}` : ""}</h2>
      {state.reused && <p className="muted">This {state.platform === "windows" ? "laptop" : "phone"} was already waiting to be set up, so here is a new code for it. Any older code no longer works.</p>}
      {left ? (
        <>
          <p className="code" aria-live="polite">{formatEnrolCode(code)}</p>
          <p className="muted">Works once. Valid until {until} ({left.toLowerCase()}).</p>
        </>
      ) : (
        <>
          <p className="error" role="alert">Expired — get a new code.</p>
          <div className="btns">
            <button className="btn" disabled={pending} onClick={getNew}>{pending ? "Making a code…" : "Get a new code"}</button>
          </div>
        </>
      )}
      {left && (state.platform === "windows" ? (
        <ol>
          <li>On the laptop, sign in to your own administrator account.</li>
          <li>Download and unzip Novrin Kids for Windows, then open PowerShell as administrator in that folder (see the set-up guide).</li>
          <li>Copy this line, paste it into PowerShell and press Enter:
            <pre className="cmd">{windowsInstallLine(user, code)}</pre>
            <CopyButton text={windowsInstallLine(user, code)} />
            {" "}If the child&apos;s Windows account is not called <code>{user}</code>, change that word first (if the name has a space, keep the quotes around it).
          </li>
          <li>Wait for <strong>Novrin Kids is installed.</strong> This page then says the laptop is linked.</li>
        </ol>
      ) : (
        <>
          <ol>
            <li>On the child&apos;s phone, open <strong>Novrin Kids</strong>.</li>
            <li>Tap <strong>Enter setup code</strong>, type the code above and tap <strong>Set up</strong>.</li>
            <li>Keep the phone on Wi-Fi or mobile data. This page then says the phone is linked.</li>
          </ol>
          {state.qrPayload ? (
            <details>
              <summary>Phone just reset to factory settings? Scan a QR code instead</summary>
              <div className="qr-setup">
                <SetupQr text={state.qrPayload} />
                <ol>
                  <li>At the phone&apos;s Welcome screen, tap the same spot 6 times.</li>
                  <li>Connect to Wi-Fi when asked.</li>
                  <li>Scan this code with the phone.</li>
                </ol>
              </div>
            </details>
          ) : null}
        </>
      ))}
      {state.error && <p className="error">{state.error}</p>}
      <div className="btns">
        {left && (
          <button className="btn secondary" disabled={pending} onClick={getNew}>{pending ? "Making a code…" : "Get a new code"}</button>
        )}
        <button className="btn secondary" onClick={onDone}>Close</button>
      </div>
    </div>
  );
}

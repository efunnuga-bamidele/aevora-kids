export function ComingSoon({ title }: { title: string }) {
  return (
    <>
      <h1>{title}</h1>
      <div className="card"><p>Coming soon.</p><p className="muted">This part of Novrin Parent is being built next.</p></div>
    </>
  );
}

/** True when `pathname` is `href` or below it ("/" matches only itself), or below any of `also`. */
export function isCurrent(pathname: string, href: string, also: string[] = []): boolean {
  const under = (p: string) => (p === "/" ? pathname === "/" : pathname === p || pathname.startsWith(`${p}/`));
  return under(href) || also.some(under);
}

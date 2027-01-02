import areas from "./areas.json";

export type AppName = keyof typeof areas;

/**
 * The application that owns an address, chosen by the first part of the path. Everything unnamed belongs to the site.
 * deploy/nginx-frontends.conf makes the same choice on the server, and tests/apps-server.cjs compares both.
 */
export function appOf(pathname: string): AppName {
  // The router ignores letter case, so /Admin opens the administration too.
  const first = pathname.split("/")[1]?.toLowerCase() ?? "";
  return (Object.keys(areas) as AppName[]).find(app => (areas[app] as string[]).includes(first)) ?? "site";
}

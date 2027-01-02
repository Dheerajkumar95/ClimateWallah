import React, {act} from "react";
import {createRoot, type Root} from "react-dom/client";
import {Link, Navigate, Route, Routes, useNavigate} from "react-router-dom";
import AppRouter, {browser} from "../AppRouter";
import {appOf, type AppName} from "../areas";

(globalThis as {IS_REACT_ACT_ENVIRONMENT?: boolean}).IS_REACT_ACT_ENVIRONMENT = true;

test("the first part of an address names its application", () => {
  for (const path of ["/admin", "/admin/", "/Admin/login", "/admin/energy"]) expect(appOf(path)).toBe("admin");
  for (const path of ["/portal/login", "/reviewer/dashboard", "/auditor"]) expect(appOf(path)).toBe("portal");
  for (const path of ["/", "", "/about", "/administration", "/energy/verify/1", "/blog/admin"]) expect(appOf(path)).toBe("site");
});

describe("an application", () => {
  let root: Root, host: HTMLDivElement;
  const open = jest.spyOn(browser, "open").mockImplementation(() => {});
  const replace = jest.spyOn(browser, "replace").mockImplementation(() => {});
  function Go() {
    const navigate = useNavigate();
    return <><Link to="/portal/login?next=1">away</Link><Link to="/admin/users">inside</Link><Link to="energy">relative</Link>
      <button onClick={() => navigate("/reviewer/dashboard", {replace: true})}>home</button></>;
  }
  const show = (address: string, app?: AppName) => act(async () => {
    window.history.replaceState(null, "", address);
    root.render(<AppRouter app={app}><Routes>
      <Route path="/admin/old" element={<Navigate to="/portal/dashboard" replace/>}/>
      <Route path="*" element={<Go/>}/>
    </Routes></AppRouter>);
  });
  const press = (name: string) => act(async () => {
    [...host.querySelectorAll<HTMLElement>("a,button")].find(item => item.textContent === name)!.click();
  });
  beforeEach(() => { open.mockClear(); replace.mockClear(); host = document.body.appendChild(document.createElement("div")); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  test("opens the address of another application as a new page", async () => {
    await show("/admin", "admin");
    await press("away");
    expect(open.mock.calls).toEqual([["http://localhost/portal/login?next=1"]]);
    await press("home");
    expect(replace.mock.calls).toEqual([["http://localhost/reviewer/dashboard"]]);
    expect(window.location.pathname).toBe("/admin");
  });
  test("keeps its own addresses in the page", async () => {
    await show("/admin", "admin");
    await press("inside");
    expect(window.location.pathname).toBe("/admin/users");
    await press("relative");
    expect(appOf(window.location.pathname)).toBe("admin");
    expect(open).not.toHaveBeenCalled();
  });
  test("follows a redirect to another application once", async () => {
    await show("/admin/old", "admin");
    expect(replace.mock.calls).toEqual([["http://localhost/portal/dashboard"]]);
  });
  test("has no borders in the single build", async () => {
    await show("/admin");
    await press("away");
    expect(window.location.pathname).toBe("/portal/login");
    expect(open).not.toHaveBeenCalled();
  });
});

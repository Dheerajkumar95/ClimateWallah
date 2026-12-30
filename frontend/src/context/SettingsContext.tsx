type Settings = {settings:Record<string,unknown>;seo:Record<string,unknown>};
import React, { createContext, useContext, useEffect, useState } from "react";
import { publicApi } from "@/lib/api";

const SettingsContext = createContext<Settings>({ settings: {}, seo: {} });

export function SettingsProvider({ children }:React.PropsWithChildren) {
  const [data, setData] = useState<Settings>({ settings: {}, seo: {} });
  useEffect(() => {
    publicApi.get<Settings>("/settings").then((r) => setData(r.data)).catch(() => {});
  }, []);
  return <SettingsContext.Provider value={data}>{children}</SettingsContext.Provider>;
}

export function useSettings() {
  return useContext(SettingsContext);
}

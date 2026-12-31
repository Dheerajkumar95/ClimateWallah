import React from "react";
import ReactDOM from "react-dom/client";
import "@/theme/styles";
import App from "@/App";

const container = document.getElementById("root");
if (!container) throw new Error("Missing application root");
const root = ReactDOM.createRoot(container);
root.render(<App />);

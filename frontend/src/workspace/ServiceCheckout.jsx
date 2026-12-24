import React, {useRef, useState} from "react";
import {api} from "@/lib/api";
import {money, openRazorpayCheckout} from "@/lib/razorpay";
import {Panel} from "@/theme/Controls";
import {toast} from "sonner";

// Submit first so that validation, ownership and complimentary access
// are resolved before any checkout is presented.
export function useServiceCheckout(id) {
  const [quote, setQuote] = useState(null);
  const [processing, setProcessing] = useState(false);
  const answer = useRef(null);
  function close(accept) {
    setProcessing(accept);
    answer.current?.(accept);
    answer.current = null;
    setQuote(null);
  }
  async function execute(action) {
    try {
      return await action();
    } catch (error) {
      const fee = error.response?.data?.detail;
      if (error.response?.status !== 402 || !fee?.product) throw error;
      const accepted = await new Promise(resolve => {
        answer.current = resolve;
        setQuote(fee);
      });
      if (!accepted) throw new Error("Payment cancelled.");
      try {
        const collection = fee.product === "energy" ? "audits" : "projects";
        const {data: order} = await api.post(`/client/${collection}/${id}/payment-order`, {
          service: fee.service, expected_paise: fee.total_paise,
        });
        const response = await openRazorpayCheckout(order, {description: fee.label, prefill: {}});
        await api.post("/payments/verify", response);
        toast.success("Payment verified. Your receipt is in Invoices & receipts.");
        return await action();
      } finally {
        setProcessing(false);
      }
    }
  }
  const panel = quote && <Panel compact title="Confirm payment" close={() => close(false)}>
    <div className="space-y-4 p-5 text-sm">
      <strong>{quote.label}</strong>
      {quote.custom_quote ? <p role="alert">{quote.message}</p> : <>
        <div className="space-y-3 rounded-2xl bg-slate-50 p-4">
          <p className="flex justify-between gap-3"><span>{quote.tier_label || "Service fee"}</span>{money(quote.subtotal_paise)}</p>
          <p className="flex justify-between">GST ({quote.gst_rate}%)<span>{money(quote.gst_paise)}</span></p>
          <p className="flex justify-between border-t pt-3 font-semibold">Total payable<span>{money(quote.total_paise)}</span></p>
        </div>
        <p>{quote.service === "expert" ? "Includes final review. You and your team can continue editing." : "Includes corrections for this project."}</p>
      </>}
      <div className="flex flex-wrap justify-end gap-3">
        <button type="button" className="rounded-full border px-4 py-2" onClick={() => close(false)}>Cancel</button>
        {!quote.custom_quote && <button type="button" className="cw-primary" onClick={() => close(true)}>Pay via Razorpay</button>}
      </div>
    </div>
  </Panel>;
  return {execute, panel, processing};
}

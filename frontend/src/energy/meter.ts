export type Bill = {month: string; confirmed?: boolean; data?: {kwh?: number | null}};
export type Comparison = {month: string; bill: number | null; meter: number | null; delta: number | null; percent: number | null};

export function compareMeterCsv(text: string,period: string[],bills: Bill[]): Comparison[]{
  const lines=text.replace(/^\uFEFF/,"").trim().split(/\r?\n/);
  if(lines.shift()?.trim().toLowerCase()!=="month,kwh"||!lines.length)
    throw new Error("Use the month,kwh header with one row per billing month.");
  const accepted=new Set(period), readings=new Map<string, number>();
  for(const [i,line] of lines.entries()){
    const columns=line.split(",").map(x=>x.trim());
    const [month,kwh]=columns;
    if(columns.length!==2||!accepted.has(month)||!/^[0-9]{4}-(0[1-9]|1[0-2])$/.test(month))
      throw new Error("Check row "+(i+2)+" against this audit’s reporting period.");
    if(readings.has(month))throw new Error("Duplicate month "+month);
    if(!/^\d{1,12}(\.\d{1,6})?$/.test(kwh))throw new Error("Enter a non-negative kWh total for "+month);
    readings.set(month,Number(kwh));
  }
  const confirmed=new Map(bills.filter(b=>b.confirmed&&Number.isFinite(b.data?.kwh)).map((b): [string, number]=>[b.month,b.data!.kwh!]));
  return period.map(month=>{
    const bill=confirmed.get(month)??null, meter=readings.get(month)??null;
    const delta=bill===null||meter===null?null:meter-bill;
    return {month,bill,meter,delta,percent:delta===null||bill===0?null:100*delta/bill!};
  });
}

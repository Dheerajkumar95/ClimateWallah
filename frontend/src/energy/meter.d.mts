export type Bill = {month:string; confirmed:boolean; data?:{kwh?:number|null}};
export type Comparison = {month:string; bill:number|null; meter:number|null; delta:number|null; percent:number|null};
export function compareMeterCsv(text:string,period:string[],bills:Bill[]):Comparison[];

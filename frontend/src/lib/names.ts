const TITLE = /^(dr|mr|mrs|ms|miss|prof|er|ar|ca|adv|shri|smt|sri|md)\.?$/i;

/** The name used in a greeting: "Dr. Anjali Rao" gives "Anjali", not "Dr.". */
export function firstName(name?: string | null): string {
  const words = (name || "").trim().split(/\s+/).filter(Boolean);
  return words.find((word, index) => index === words.length - 1 || !TITLE.test(word)) || "";
}

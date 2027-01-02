import {z} from "zod";

export const principalSchema = z.object({
  id: z.string().min(1),
  role: z.enum(["admin","client","reviewer","auditor"]),
  name: z.string().nullish(),
  email: z.string().nullish(),
  login_id: z.string().nullish(),
  public_id: z.string().nullish(),
  super_admin: z.boolean().optional(),
  auditor_status: z.string().nullish(), reviewer_status: z.string().nullish(), is_demo: z.boolean().optional(),
}).passthrough();
export type Principal = z.infer<typeof principalSchema>;
export type Role = Principal["role"];
// null while restoring the session, false for a signed-out browser.
export type SessionUser = Principal | false | null;
export interface Session {
  user: SessionUser;
  setUser(value: SessionUser): void;
  login(identifier: string, password: string, adminOnly?: boolean): Promise<Principal>;
  verifyOtp(email: string, otp: string): Promise<Principal>;
  logout(): Promise<void>;
  check(): Promise<void>;
}
/** The account behind a guarded route, where the session check has already passed. */
export type SignedInUser = Principal & {
  delegated?: boolean;
  permissions?: Record<string, string | undefined>;
};
export type SignedInSession = Omit<Session, "user"> & {user: SignedInUser};

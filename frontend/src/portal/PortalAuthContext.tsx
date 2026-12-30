import { useSession } from '@/context/AuthContext';
export function PortalAuthProvider({children}:React.PropsWithChildren) { return children; }
export function usePortalAuth() { return useSession(); }
export {apiError} from '@/lib/api';

import { useSession } from '@/context/AuthContext';
export function PortalAuthProvider({children}) { return children; }
export function usePortalAuth() { return useSession(); }
export {apiError} from '@/lib/api';

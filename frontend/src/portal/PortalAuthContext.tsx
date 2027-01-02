import { useSession } from '@/context/AuthContext';
export function usePortalAuth() { return useSession(); }
export {apiError} from '@/lib/api';

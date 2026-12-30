import type {Role} from './principal';
export function roleHome(role: Role): string;
export function roleAllows(role: Role, path: unknown): boolean;
export function loginDestination(role: Role, from: unknown): string;

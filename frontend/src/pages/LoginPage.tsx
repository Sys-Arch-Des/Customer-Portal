import { LoginForm } from '../modules/auth/ui/LoginForm';

export function LoginPage({ booking }: { booking?: { backTo: string } } = {}) {
  return <LoginForm booking={booking} />;
}

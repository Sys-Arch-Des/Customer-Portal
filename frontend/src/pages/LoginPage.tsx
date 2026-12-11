import { Link } from 'react-router-dom';
import { LoginForm } from '../modules/auth/ui/AuthForms';

export function LoginPage() {
  return <main className="page auth-page"><LoginForm /><p className="auth-page__footer">New to RoomScanner? <Link to="/register">Create an account</Link></p></main>;
}

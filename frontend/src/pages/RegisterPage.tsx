import { Link } from 'react-router-dom';
import { RegisterForm } from '../modules/auth/ui/AuthForms';

export function RegisterPage() {
  return <main className="page auth-page"><RegisterForm /><p className="auth-page__footer">Already registered? <Link to="/login">Sign in</Link></p></main>;
}

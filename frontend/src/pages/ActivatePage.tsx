import { Link } from 'react-router-dom';
import { ActivateForm } from '../modules/auth/ui/AuthForms';

export function ActivatePage() {
  return <main className="page auth-page"><ActivateForm /><p className="auth-page__footer"><Link to="/register">Create another account</Link></p></main>;
}

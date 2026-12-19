import { ProfileForm } from '../modules/profile/ui/ProfileForm';

/* Route-level composition stays separate from the Profile business module. */
export function ProfilePage() {
  return (
    <main className="page">
      <ProfileForm />
    </main>
  );
}
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { useAvatar } from '../modules/profile/hooks/useAvatar';
import { useProfile, useProfileForm } from '../modules/profile/hooks/useProfile';
import type { CustomerProfile } from '../modules/profile/services/profileService';
import { ChangePhoto, EditProfile, ProfileView } from '../modules/profile/ui/ProfileViews';
import { CatalogueLayout, Problem } from '../modules/search/ui/CatalogueLayout';

// `/profile`: read-only (CP-UI-12).
export function ProfilePage() {
  const { state } = useLocation() as { state: { saved?: string } | null };
  const navigate = useNavigate();
  const [saved] = useState(state?.saved);
  useEffect(() => {
    if (state?.saved) void navigate('/profile', { replace: true, state: null }); // a reload does not say it again
  }, [navigate, state]);
  return <ProfileFrame>{profile => <ProfileView profile={profile} saved={saved} />}</ProfileFrame>;
}

// `/profile/edit`: the customer's details (CP-PROFILE-S01, U01, U02).
export function EditProfilePage() {
  return <ProfileFrame>{profile => <ProfileEditor profile={profile} />}</ProfileFrame>;
}

// `/profile/photo`: crop and upload a photo (CP-PROFILE-M01).
export function ChangePhotoPage() {
  return <ProfileFrame>{profile => <PhotoEditor profile={profile} />}</ProfileFrame>;
}

function ProfileEditor({ profile }: { profile: CustomerProfile }) {
  return <EditProfile profile={profile} form={useProfileForm(profile, useBackToProfile())} />;
}

function PhotoEditor({ profile }: { profile: CustomerProfile }) {
  return <ChangePhoto profile={profile} avatar={useAvatar(useBackToProfile('Your profile photo is saved.'))} />;
}

function useBackToProfile(defaultMessage?: string) {
  const navigate = useNavigate();
  const open = useRef(false);
  useEffect(() => {
    open.current = true;
    return () => { open.current = false; };
  }, []);
  // A customer who left the page while it was saving stays where they are
  return (saved = defaultMessage) => { if (open.current) void navigate('/profile', { state: { saved } }); };
}

function ProfileFrame({ children }: { children: (profile: CustomerProfile) => ReactNode }) {
  const { profile, error, retry } = useProfile();
  return (
    <CatalogueLayout active="profile">
      {error ? <Problem error={error} retry={retry} />
        : profile ? children(profile) : <p role="status">Loading your profile…</p>}
    </CatalogueLayout>
  );
}

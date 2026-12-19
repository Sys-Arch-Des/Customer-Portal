import { BrowserRouter, Outlet, Route, Routes } from 'react-router-dom';
import { SessionProvider } from './state/session/SessionProvider';
import { useSession } from './state/session/useSession';
import { HomePage } from './pages/HomePage';
import { SearchPage, ProviderRoomsPage, RoomDetailPage } from './pages/SearchPages';
import { MyReviewsPage, ProviderReviewsPage, WriteReviewPage } from './pages/MyReviewsPage';
import { ProfilePage } from './pages/ProfilePage';
import { NotFoundPage } from './pages/NotFoundPage';
import { RegisterPage } from './pages/RegisterPage';
import { ActivatePage } from './pages/ActivatePage';
import { LoginPage } from './pages/LoginPage';
import { LogoutPage } from './pages/LogoutPage';
import { GoogleCallbackPage } from './pages/GoogleCallbackPage';
import { authService } from './modules/auth/services/authService';

function RequireSession() {
  const { isAuthenticated } = useSession();
  // LoginPage handles restoration, retry and sign-in without losing the requested route.
  return isAuthenticated ? <Outlet /> : <LoginPage />;
}

export function App() {
  return (
    <SessionProvider refreshSession={authService.refresh} getCurrentCustomer={authService.getCurrentCustomer}>
      <BrowserRouter>
        <Routes>
          <Route path="/" element={<HomePage />} />
          <Route path="/search" element={<SearchPage />} />
          <Route path="/providers/:providerId/rooms" element={<ProviderRoomsPage />} />
          <Route path="/rooms/:roomId" element={<RoomDetailPage />} />
          <Route path="/providers/:providerId/reviews" element={<ProviderReviewsPage />} />
          <Route element={<RequireSession />}>
            <Route path="/reviews/new" element={<WriteReviewPage />} />
            <Route path="/reviews/me" element={<MyReviewsPage />} />
            <Route path="/profile" element={<ProfilePage />} />
          </Route>
          <Route path="/register" element={<RegisterPage />} />
          <Route path="/activate" element={<ActivatePage />} />
          <Route path="/login" element={<LoginPage />} />
          <Route path="/logout" element={<LogoutPage />} />
          <Route path="/auth/google/callback" element={<GoogleCallbackPage />} />
          <Route path="*" element={<NotFoundPage />} />
        </Routes>
      </BrowserRouter>
    </SessionProvider>
  );
}

import { BrowserRouter, Route, Routes } from 'react-router-dom';
import { SessionProvider } from './state/session/SessionProvider';
import { HomePage } from './pages/HomePage';
import { MyReviewsPage } from './pages/MyReviewsPage';
import { NotFoundPage } from './pages/NotFoundPage';
import { RegisterPage } from './pages/RegisterPage';
import { ActivatePage } from './pages/ActivatePage';
import { LoginPage } from './pages/LoginPage';
import { LogoutPage } from './pages/LogoutPage';
import { authService } from './modules/auth/services/authService';

export function App() {
  return (
    <SessionProvider refreshSession={authService.refresh} getCurrentCustomer={authService.getCurrentCustomer}>
      <BrowserRouter>
        <Routes>
          <Route path="/" element={<HomePage />} />
          <Route path="/reviews/me" element={<MyReviewsPage />} />
          <Route path="/register" element={<RegisterPage />} />
          <Route path="/activate" element={<ActivatePage />} />
          <Route path="/login" element={<LoginPage />} />
          <Route path="/logout" element={<LogoutPage />} />
          {/* Feature pages are added per module: search, bookings, events, profile */}
          <Route path="*" element={<NotFoundPage />} />
        </Routes>
      </BrowserRouter>
    </SessionProvider>
  );
}

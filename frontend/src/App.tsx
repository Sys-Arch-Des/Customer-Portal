import { BrowserRouter, Outlet, Route, Routes, useLocation } from 'react-router-dom';
import { SessionProvider } from './state/session/SessionProvider';
import { useSession } from './state/session/useSession';
import { HomePage } from './pages/HomePage';
import { SearchPage, ProviderRoomsPage, RoomDetailPage } from './pages/SearchPages';
import { MyReviewsPage, ProviderReviewsPage, WriteReviewPage } from './pages/MyReviewsPage';
import { ProfilePage } from './pages/ProfilePage';
import { QuoteHoldPage, StayDetailsPage, MyBookingsPage, BookingStatusPage } from './pages/BookingPages';
import { BuyPremiumPage, MembershipPage, PaymentPage } from './pages/MembershipPages';
import { EventDetailPage, EventsPage, FavouriteEventsPage } from './pages/EventPages';
import { AdminEventsPage, EventEditorPage } from './pages/AdminEventPages';
import { NotFoundPage } from './pages/NotFoundPage';
import { RegisterPage } from './pages/RegisterPage';
import { ActivatePage } from './pages/ActivatePage';
import { LoginPage } from './pages/LoginPage';
import { LogoutPage } from './pages/LogoutPage';
import { GoogleCallbackPage } from './pages/GoogleCallbackPage';
import { authService } from './modules/auth/services/authService';
import { NotificationsPage } from './pages/NotificationsPage';
import { NotificationProvider } from './modules/notifications/ui/NotificationProvider';

function RequireSession() {
  const { isAuthenticated } = useSession();
  // LoginPage handles restoration, retry and sign-in without losing the requested route.
  return isAuthenticated ? <Outlet /> : <LoginPage />;
}

/** Booking needs a session; a guest signs in on the same URL and continues with the selected room. */
function RequireBookingSession() {
  const { isAuthenticated } = useSession();
  const { pathname, search } = useLocation();
  return isAuthenticated ? <Outlet /> : <LoginPage booking={{ backTo: pathname.replace(/\/book$/, '') + search }} />;
}

export function App() {
  return (
    <SessionProvider refreshSession={authService.refresh} getCurrentCustomer={authService.getCurrentCustomer}>
      <BrowserRouter>
        <NotificationProvider>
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
            <Route path="/notifications" element={<NotificationsPage />} />
            <Route path="/membership" element={<MembershipPage />} />
            <Route path="/membership/buy" element={<BuyPremiumPage />} />
            <Route path="/events" element={<EventsPage />} />
            <Route path="/events/favourites" element={<FavouriteEventsPage />} />
            <Route path="/events/:eventId" element={<EventDetailPage />} />
            <Route path="/admin/events" element={<AdminEventsPage />} />
            <Route path="/admin/events/new" element={<EventEditorPage />} />
            <Route path="/admin/events/:eventId/edit" element={<EventEditorPage />} />
          </Route>
          <Route element={<RequireBookingSession />}>
            <Route path="/rooms/:roomId/book" element={<StayDetailsPage />} />
          </Route>
          <Route element={<RequireSession />}>
            <Route path="/booking-quotes/:quoteId" element={<QuoteHoldPage />} />
            <Route path="/bookings" element={<MyBookingsPage />} />
            <Route path="/bookings/:orderId" element={<BookingStatusPage />} />
            <Route path="/payments/:paymentId" element={<PaymentPage />} />
          </Route>
          <Route path="/register" element={<RegisterPage />} />
          <Route path="/activate" element={<ActivatePage />} />
          <Route path="/login" element={<LoginPage />} />
          <Route path="/logout" element={<LogoutPage />} />
          <Route path="/auth/google/callback" element={<GoogleCallbackPage />} />
          <Route path="*" element={<NotFoundPage />} />
        </Routes>
        </NotificationProvider>
      </BrowserRouter>
    </SessionProvider>
  );
}

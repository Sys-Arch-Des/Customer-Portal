import { BrowserRouter, Route, Routes } from 'react-router-dom';
import { SessionProvider } from './state/session/SessionProvider';
import { HomePage } from './pages/HomePage';
import { MyReviewsPage } from './pages/MyReviewsPage';
import { NotFoundPage } from './pages/NotFoundPage';

export function App() {
  return (
    <SessionProvider>
      <BrowserRouter>
        <Routes>
          <Route path="/" element={<HomePage />} />
          <Route path="/reviews/me" element={<MyReviewsPage />} />
          {/* Feature pages are added per module: auth, search, bookings, events, profile */}
          <Route path="*" element={<NotFoundPage />} />
        </Routes>
      </BrowserRouter>
    </SessionProvider>
  );
}

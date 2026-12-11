import { BrowserRouter, Route, Routes } from 'react-router-dom';
import { SessionProvider } from './state/session/SessionProvider';
import { HomePage } from './pages/HomePage';
import { NotFoundPage } from './pages/NotFoundPage';

export function App() {
  return (
    <SessionProvider>
      <BrowserRouter>
        <Routes>
          <Route path="/" element={<HomePage />} />
          {/* Feature pages are added per module: auth, search, bookings, reviews, events, profile */}
          <Route path="*" element={<NotFoundPage />} />
        </Routes>
      </BrowserRouter>
    </SessionProvider>
  );
}

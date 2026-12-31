import { Navigate, Route, Routes, useLocation } from 'react-router-dom';
import { Layout } from './components/Layout';
import { SessionProvider, useSession } from './hooks/session';
import { ToastProvider } from './hooks/toast';
import { ForgotPassword, Login, Register, ResetPassword } from './pages/Auth';
import { Calls } from './pages/Calls';
import { Dashboard } from './pages/Dashboard';
import { FilePage } from './pages/FilePage';
import { FolderPage } from './pages/FolderPage';
import { Favourites, Recent, Shared } from './pages/Lists';
import { Notifications } from './pages/Notifications';
import { People } from './pages/People';
import { PublicLink } from './pages/PublicLink';
import { Search } from './pages/Search';
import { Settings } from './pages/Settings';
import { Trash } from './pages/Trash';
import { WorkspacePage } from './pages/WorkspacePage';
import { Workspaces } from './pages/Workspaces';

function SignedOut() {
  const location = useLocation();
  const target = (location.state as { from?: string } | null)?.from ?? location.pathname + location.search;
  return (
    <Routes>
      <Route path="/login" element={<Login />} />
      <Route path="/register" element={<Register />} />
      <Route path="/forgot-password" element={<ForgotPassword />} />
      <Route path="*" element={<Navigate to="/login" replace state={{ from: target }} />} />
    </Routes>
  );
}

function MyDrive() {
  const drive = useSession().workspaces.find((w) => w.type === 'PERSONAL');
  return drive ? <Navigate to={`/folders/${drive.rootFolderId}`} replace /> : null;
}

function Pages() {
  const { me } = useSession();
  const from = (useLocation().state as { from?: string } | null)?.from;
  if (!me) return <SignedOut />;
  return (
    <Routes>
      <Route element={<Layout key={me.id} />}>
        <Route index element={<Dashboard />} />
        <Route path="drive" element={<MyDrive />} />
        <Route path="folders/:id" element={<FolderPage />} />
        <Route path="files/:id" element={<FilePage />} />
        <Route path="workspaces" element={<Workspaces />} />
        <Route path="workspaces/:id" element={<WorkspacePage />} />
        <Route path="shared" element={<Shared />} />
        <Route path="favourites" element={<Favourites />} />
        <Route path="recent" element={<Recent />} />
        <Route path="search" element={<Search />} />
        <Route path="trash" element={<Trash />} />
        <Route path="people" element={<People />} />
        <Route path="calls" element={<Calls />} />
        <Route path="notifications" element={<Notifications />} />
        <Route path="settings" element={<Settings />} />
        <Route path="login" element={<Navigate to={from && from !== '/login' ? from : '/'} replace />} />
        <Route path="register" element={<Navigate to="/" replace />} />
        <Route path="*" element={<div className="empty"><h1>Page not found</h1></div>} />
      </Route>
    </Routes>
  );
}

export function App() {
  return (
    <ToastProvider>
      <Routes>
        <Route path="/s" element={<PublicLink />} />
        <Route path="/reset-password" element={<ResetPassword />} />
        <Route path="*" element={<SessionProvider><Pages /></SessionProvider>} />
      </Routes>
    </ToastProvider>
  );
}

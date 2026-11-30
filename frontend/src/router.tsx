import { Outlet, createRootRoute, createRoute, createRouter } from '@tanstack/react-router';
import { SessionProvider } from './auth/SessionProvider';
import { AppLayout } from './layout/AppLayout';
import { DestructionFormPage } from './pages/DestructionFormPage';
import { HomePage } from './pages/HomePage';
import { ListsPage } from './pages/ListsPage';
import { ProtocolDetailPage } from './pages/ProtocolDetailPage';
import { ProtocolsPage } from './pages/ProtocolsPage';
import { PullsPage } from './pages/PullsPage';
import { TestingPage } from './pages/TestingPage';
import { FlaggedResultsPage } from './pages/FlaggedResultsPage';
import { ImportResultsPage } from './pages/ImportResultsPage';
import { ReviewPage } from './pages/ReviewPage';
import { EvaluationDetailPage } from './pages/EvaluationDetailPage';
import { EvaluationsPage } from './pages/EvaluationsPage';
import { NewEvaluationPage } from './pages/NewEvaluationPage';
import { ReportsPage } from './pages/ReportsPage';
import { ResultsEntryPage } from './pages/ResultsEntryPage';
import { SchedulingSettingsPage } from './pages/SchedulingSettingsPage';
import { StudiesPage } from './pages/StudiesPage';
import { StudyDetailPage } from './pages/StudyDetailPage';
import { StudyLoginPage } from './pages/StudyLoginPage';
import { SpecificationDetailPage } from './pages/SpecificationDetailPage';
import { SpecificationsPage } from './pages/SpecificationsPage';
import { NotFoundPage } from './pages/NotFoundPage';
import { str } from './searchParams';
import { ProductDetailPage } from './pages/ProductDetailPage';
import { ProductsPage } from './pages/ProductsPage';
import { SignedOutPage } from './pages/SignedOutPage';
import { WelcomePage } from './pages/WelcomePage';
import { TestMethodsPage } from './pages/TestMethodsPage';

/**
 * Routes. Everything under the pathless "app" route needs a session (SessionProvider sends visitors without one
 * to /welcome); /welcome and /signed-out do not.
 */
const rootRoute = createRootRoute({ component: Outlet, notFoundComponent: NotFoundPage });

const signedOutRoute = createRoute({ getParentRoute: () => rootRoute, path: '/signed-out', component: SignedOutPage });
const welcomeRoute = createRoute({ getParentRoute: () => rootRoute, path: '/welcome', component: WelcomePage });

const appRoute = createRoute({
  getParentRoute: () => rootRoute,
  id: 'app',
  component: () => (
    <SessionProvider>
      <AppLayout>
        <Outlet />
      </AppLayout>
    </SessionProvider>
  ),
});

/** `?new=1` opens the create dialog (quick actions on the home page). */
export interface ListSearch {
  new?: string;
}
const listSearch = (search: Record<string, unknown>): ListSearch => ({
  new: typeof search.new === 'string' ? search.new : undefined,
});

const indexRoute = createRoute({ getParentRoute: () => appRoute, path: '/', component: HomePage });
const productsRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/products',
  component: ProductsPage,
  validateSearch: listSearch,
});
const productRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/products/$productId',
  component: ProductDetailPage,
});
const testMethodsRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/test-methods',
  component: TestMethodsPage,
  validateSearch: listSearch,
});

const listsRoute = createRoute({ getParentRoute: () => appRoute, path: '/lists', component: ListsPage });

/** `?new=1&productId=…` opens the create dialog for a product (from the product page). */
const specificationsRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/specifications',
  component: SpecificationsPage,
  validateSearch: (search: Record<string, unknown>): { new?: string; productId?: string } => ({
    new: str(search.new),
    productId: str(search.productId),
  }),
});
/** `?v=<version id>` selects a version; `&signing=1` marks the return from re-authentication. */
const specificationRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/specifications/$specId',
  component: SpecificationDetailPage,
  validateSearch: (search: Record<string, unknown>): { v?: string; signing?: string } => ({
    v: str(search.v),
    signing: str(search.signing),
  }),
});

const protocolsRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/protocols',
  component: ProtocolsPage,
  validateSearch: (search: Record<string, unknown>): { new?: string; productId?: string } => ({
    new: str(search.new),
    productId: str(search.productId),
  }),
});
const protocolRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/protocols/$protocolId',
  component: ProtocolDetailPage,
  validateSearch: (search: Record<string, unknown>): { v?: string; signing?: string } => ({
    v: str(search.v),
    signing: str(search.signing),
  }),
});

const studiesRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/studies',
  component: StudiesPage,
});
const studyLoginRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/studies/new',
  component: StudyLoginPage,
  validateSearch: (search: Record<string, unknown>): { productId?: string; copyFrom?: string } => ({
    productId: str(search.productId),
    copyFrom: str(search.copyFrom),
  }),
});
const studyRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/studies/$studyId',
  component: StudyDetailPage,
  validateSearch: (search: Record<string, unknown>): { signing?: string } => ({ signing: str(search.signing) }),
});

const destructionFormRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/studies/$studyId/destruction/$entryId',
  component: DestructionFormPage,
});

const pullsRoute = createRoute({ getParentRoute: () => appRoute, path: '/pulls', component: PullsPage });
const testingRoute = createRoute({ getParentRoute: () => appRoute, path: '/testing', component: TestingPage });
const reviewRoute = createRoute({ getParentRoute: () => appRoute, path: '/review', component: ReviewPage });
const importResultsRoute = createRoute({ getParentRoute: () => appRoute, path: '/import-results', component: ImportResultsPage });
const flaggedRoute = createRoute({ getParentRoute: () => appRoute, path: '/flagged', component: FlaggedResultsPage });
/** `?signing=1` marks the return from re-authentication (a review or approval signature). */
const resultsRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/results/$timepointId',
  component: ResultsEntryPage,
  validateSearch: (search: Record<string, unknown>): { signing?: string } => ({ signing: str(search.signing) }),
});

const evaluationsRoute = createRoute({ getParentRoute: () => appRoute, path: '/evaluations', component: EvaluationsPage });
const newEvaluationRoute = createRoute({ getParentRoute: () => appRoute, path: '/evaluations/new', component: NewEvaluationPage });
/** `?signing=1` marks the return from re-authentication (the evaluation's signature). */
const evaluationRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/evaluations/$evaluationId',
  component: EvaluationDetailPage,
  validateSearch: (search: Record<string, unknown>): { signing?: string } => ({ signing: str(search.signing) }),
});

/** `?signing=1` marks the return from re-authentication (a report's signature). */
const reportsRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/reports',
  component: ReportsPage,
  validateSearch: (search: Record<string, unknown>): { signing?: string } => ({ signing: str(search.signing) }),
});

const schedulingSettingsRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/settings/scheduling',
  component: SchedulingSettingsPage,
});

const routeTree = rootRoute.addChildren([
  signedOutRoute,
  welcomeRoute,
  appRoute.addChildren([
    indexRoute,
    productsRoute,
    productRoute,
    specificationsRoute,
    specificationRoute,
    protocolsRoute,
    protocolRoute,
    studiesRoute,
    studyLoginRoute,
    studyRoute,
    destructionFormRoute,
    pullsRoute,
    testingRoute,
    resultsRoute,
    flaggedRoute,
    importResultsRoute,
    reviewRoute,
    evaluationsRoute,
    newEvaluationRoute,
    evaluationRoute,
    reportsRoute,
    schedulingSettingsRoute,
    testMethodsRoute,
    listsRoute,
  ]),
]);

export const router = createRouter({ routeTree });

declare module '@tanstack/react-router' {
  interface Register {
    router: typeof router;
  }
}

package de.soderer.applicationbase;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ExecutionException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import de.soderer.pac.utilities.ProxyConfiguration;
import de.soderer.pac.utilities.ProxyConfiguration.ProxyConfigurationType;
import de.soderer.utilities.Credentials;
import de.soderer.utilities.LangResources;
import de.soderer.utilities.UserError;
import de.soderer.utilities.worker.WorkerParentSimple;
import de.soderer.utilities.worker.WorkerSimple;

/**
 * Tests of the download and copy of update files by {@link ApplicationUpdateUtilities}, with a local http server.
 */
@SuppressWarnings("static-method")
public class ApplicationUpdateUtilitiesDownloadTest {
	static {
		// No test opens a window, unless the GUI tests are enabled explicitly
		TestHelper.configureHeadless();
	}

	private static final byte[] UPDATE_FILE_CONTENT = "Update file content".getBytes(StandardCharsets.UTF_8);

	/** Password with characters that must be form url encoded */
	private static final String PASSWORD = "s3cr&t +%=ü";

	/** Former download location format with credentials in the URL, the parameters are removed before the download */
	private static final String LEGACY_PROTECTED_LOCATION = "/protected.jar?user=<username>&pw=<password>&username=<username>&password=<password>";

	private File tempDirectory;
	private File downloadTempFile;
	private TestHttpServer server;

	@BeforeEach
	public void setUp() throws Exception {
		tempDirectory = TestHelper.createTempDirectory("ApplicationUpdateUtilitiesDownloadTest");
		downloadTempFile = new File(tempDirectory, "temp_TestApp.jar");
		server = TestHttpServer.builder()
				.withResponse("/TestApp.jar", 200, UPDATE_FILE_CONTENT)
				.withResponse("/unauthorized.jar", 401, "Unauthorized")
				.withResponse("/missing.jar", 404, "Not found")
				.withRequestHandler("/protected.jar", request -> {
					// Like download.php on soderer.de: credentials only via POST body
					if ("POST".equals(request.getMethod())
							&& "alice".equals(request.getFormParameters().get("username"))
							&& PASSWORD.equals(request.getFormParameters().get("password"))) {
						return new TestHttpServer.Response(200, UPDATE_FILE_CONTENT);
					} else {
						return new TestHttpServer.Response(401, "Unauthorized");
					}
				}).start();
	}

	@AfterEach
	public void tearDown() {
		server.close();
		TestHelper.deleteRecursively(tempDirectory);
	}

	private boolean getNewApplicationVersionFile(final ApplicationUpdateParent updateParent, final String username, final char[] password, final String updateFileLocation) throws Exception {
		return (Boolean) TestHelper.invokeStatic(ApplicationUpdateUtilities.class, "getNewApplicationVersionFile",
				new Class<?>[] { ApplicationUpdateParent.class, String.class, char[].class, String.class, ProxyConfiguration.class, File.class },
				updateParent, username, password, updateFileLocation, null, downloadTempFile);
	}

	private boolean getNewNonInteractiveApplicationVersionFile(final String username, final char[] password, final String updateFileLocation, final ProxyConfiguration proxyConfiguration) throws Exception {
		return (Boolean) TestHelper.invokeStatic(ApplicationUpdateUtilities.class, "getNewNonInteractiveApplicationVersionFile",
				new Class<?>[] { String.class, char[].class, String.class, ProxyConfiguration.class, File.class },
				username, password, updateFileLocation, proxyConfiguration, downloadTempFile);
	}

	private static boolean runWorker(final ApplicationUpdateParent updateParent, final WorkerSimple<Boolean> worker) throws Exception {
		return (Boolean) TestHelper.invokeStatic(ApplicationUpdateUtilities.class, "runWorker", new Class<?>[] { ApplicationUpdateParent.class, WorkerSimple.class }, updateParent, worker);
	}

	private void assertDownloaded() throws Exception {
		assertTrue(downloadTempFile.exists());
		assertArrayEquals(UPDATE_FILE_CONTENT, Files.readAllBytes(downloadTempFile.toPath()));
	}

	private File createLocalUpdateFile() throws Exception {
		final File localUpdateFile = new File(tempDirectory, "local_update.jar");
		Files.write(localUpdateFile.toPath(), UPDATE_FILE_CONTENT);
		return localUpdateFile;
	}

	// ===== Interactive download =====

	@Test
	public void testInteractiveDownload() throws Exception {
		// An old leftover download file is replaced
		Files.write(downloadTempFile.toPath(), "old".getBytes(StandardCharsets.UTF_8));

		final TestUpdateParent updateParent = new TestUpdateParent();
		assertTrue(getNewApplicationVersionFile(updateParent, null, null, server.getBaseUrl() + "/TestApp.jar"));
		assertDownloaded();
		assertEquals(1, updateParent.downloadStartCount);
		assertTrue(updateParent.progressCount > 0);
		assertTrue(updateParent.errors.isEmpty(), updateParent.getErrorsText());
	}

	/**
	 * Checks that the credentials were never sent in a URL and only after a first request without credentials
	 */
	private void assertCredentialsOnlyInPostBody() {
		final List<TestHttpServer.Request> requests = server.getRequests();
		assertEquals("GET", requests.get(0).getMethod());
		assertTrue(requests.get(0).getFormParameters().isEmpty());
		for (final TestHttpServer.Request request : requests) {
			final String query = request.getUri().getRawQuery();
			assertNull(query, "Credentials or placeholders in URL: " + request.getUri());
		}
	}

	@Test
	public void testInteractiveDownloadWithGivenCredentials() throws Exception {
		final TestUpdateParent updateParent = new TestUpdateParent();
		assertTrue(getNewApplicationVersionFile(updateParent, "alice", PASSWORD.toCharArray(), server.getBaseUrl() + "/protected.jar"));
		assertDownloaded();
		assertTrue(updateParent.credentialRequests.isEmpty());
		assertTrue(updateParent.errors.isEmpty(), updateParent.getErrorsText());
		assertEquals(2, server.getRequests().size());
		assertEquals("POST", server.getRequests().get(1).getMethod());
		assertCredentialsOnlyInPostBody();
	}

	@Test
	public void testInteractiveDownloadWithGivenCredentialsAndLegacyPlaceholders() throws Exception {
		final TestUpdateParent updateParent = new TestUpdateParent();
		assertTrue(getNewApplicationVersionFile(updateParent, "alice", PASSWORD.toCharArray(), server.getBaseUrl() + LEGACY_PROTECTED_LOCATION));
		assertDownloaded();
		assertTrue(updateParent.credentialRequests.isEmpty());
		assertCredentialsOnlyInPostBody();
	}

	@Test
	public void testInteractiveDownloadWithoutAuthenticationSendsNoCredentials() throws Exception {
		final TestUpdateParent updateParent = new TestUpdateParent();
		// Given credentials are only sent, if the server requires them
		assertTrue(getNewApplicationVersionFile(updateParent, "alice", PASSWORD.toCharArray(), server.getBaseUrl() + "/TestApp.jar"));
		assertDownloaded();
		assertEquals(1, server.getRequests().size());
		assertEquals("GET", server.getRequests().get(0).getMethod());
		assertTrue(server.getRequests().get(0).getFormParameters().isEmpty());
	}

	@Test
	public void testInteractiveDownloadAsksForUsernameAndPassword() throws Exception {
		final TestUpdateParent updateParent = new TestUpdateParent();
		updateParent.credentialsAnswers.add(new Credentials("alice", PASSWORD.toCharArray()));
		assertTrue(getNewApplicationVersionFile(updateParent, null, null, server.getBaseUrl() + "/protected.jar"));
		assertDownloaded();
		assertEquals(1, updateParent.credentialRequests.size());
		assertArrayEquals(new boolean[] { true, true, true }, updateParent.credentialRequests.get(0));
		assertEquals(LangResources.get("enterDownloadCredentials"), updateParent.credentialTexts.get(0));
		assertCredentialsOnlyInPostBody();
	}

	@Test
	public void testInteractiveDownloadAsksForCredentialsIfPreconfiguredAreIncomplete() throws Exception {
		// Only a username or only a password is not sent, the user is asked for both
		final TestUpdateParent usernameOnlyParent = new TestUpdateParent();
		usernameOnlyParent.credentialsAnswers.add(new Credentials("alice", PASSWORD.toCharArray()));
		assertTrue(getNewApplicationVersionFile(usernameOnlyParent, "alice", null, server.getBaseUrl() + "/protected.jar"));
		assertDownloaded();
		assertArrayEquals(new boolean[] { true, true, true }, usernameOnlyParent.credentialRequests.get(0));

		Files.delete(downloadTempFile.toPath());
		final TestUpdateParent passwordOnlyParent = new TestUpdateParent();
		passwordOnlyParent.credentialsAnswers.add(new Credentials("alice", PASSWORD.toCharArray()));
		assertTrue(getNewApplicationVersionFile(passwordOnlyParent, null, PASSWORD.toCharArray(), server.getBaseUrl() + "/protected.jar"));
		assertDownloaded();
		assertArrayEquals(new boolean[] { true, true, true }, passwordOnlyParent.credentialRequests.get(0));
	}

	@Test
	public void testInteractiveDownloadCredentialsCanceled() throws Exception {
		final String[] locations = new String[] {
				server.getBaseUrl() + "/protected.jar",
				server.getBaseUrl() + LEGACY_PROTECTED_LOCATION };
		for (final String location : locations) {
			final TestUpdateParent updateParent = new TestUpdateParent();
			assertFalse(getNewApplicationVersionFile(updateParent, null, null, location));
			assertEquals(1, updateParent.errors.size());
			assertEquals(LangResources.get("canceledByUser"), updateParent.errors.get(0));
			assertFalse(downloadTempFile.exists());
		}
	}

	@Test
	public void testInteractiveDownloadEmptyCredentials() throws Exception {
		final TestUpdateParent emptyPasswordParent = new TestUpdateParent();
		emptyPasswordParent.credentialsAnswers.add(new Credentials("alice", new char[0]));
		assertFalse(getNewApplicationVersionFile(emptyPasswordParent, null, null, server.getBaseUrl() + "/protected.jar"));
		assertEquals(LangResources.get("usernameAndPasswordRequired"), emptyPasswordParent.errors.get(0));

		final TestUpdateParent emptyUsernameParent = new TestUpdateParent();
		emptyUsernameParent.credentialsAnswers.add(new Credentials("", PASSWORD.toCharArray()));
		assertFalse(getNewApplicationVersionFile(emptyUsernameParent, null, null, server.getBaseUrl() + "/protected.jar"));
		assertEquals(LangResources.get("usernameAndPasswordRequired"), emptyUsernameParent.errors.get(0));
	}

	@Test
	public void testInteractiveDownloadRetriesAfterWrongCredentials() throws Exception {
		final TestUpdateParent updateParent = new TestUpdateParent();
		updateParent.credentialsAnswers.add(new Credentials("alice", PASSWORD.toCharArray()));
		// The preconfigured credentials are wrong, so the user is asked for other credentials
		assertTrue(getNewApplicationVersionFile(updateParent, "bob", "wrong".toCharArray(), server.getBaseUrl() + "/protected.jar"));
		assertDownloaded();
		assertEquals(1, updateParent.errors.size());
		assertTrue(updateParent.errors.get(0).startsWith("Update error:"), updateParent.getErrorsText());
		assertEquals(1, updateParent.credentialRequests.size());
		// Not the first request anymore
		assertArrayEquals(new boolean[] { true, true, false }, updateParent.credentialRequests.get(0));
		assertCredentialsOnlyInPostBody();
	}

	@Test
	public void testInteractiveDownloadRetryCanceled() throws Exception {
		final TestUpdateParent updateParent = new TestUpdateParent();
		updateParent.credentialsAnswers.add(new Credentials("bob", "wrong".toCharArray()));
		assertFalse(getNewApplicationVersionFile(updateParent, null, null, server.getBaseUrl() + "/protected.jar"));
		assertEquals(2, updateParent.credentialRequests.size());
		assertArrayEquals(new boolean[] { true, true, true }, updateParent.credentialRequests.get(0));
		assertArrayEquals(new boolean[] { true, true, false }, updateParent.credentialRequests.get(1));
		assertEquals(2, updateParent.errors.size());
		assertEquals(LangResources.get("canceledByUser"), updateParent.errors.get(1));
		assertFalse(downloadTempFile.exists());
	}

	@Test
	public void testInteractiveDownloadUnauthorizedAsksForCredentials() throws Exception {
		// The server decides by HTTP 401, whether credentials are needed, placeholders in the URL are not required
		final TestUpdateParent updateParent = new TestUpdateParent();
		assertFalse(getNewApplicationVersionFile(updateParent, null, null, server.getBaseUrl() + "/unauthorized.jar"));
		assertEquals(1, updateParent.credentialRequests.size());
		assertEquals(1, updateParent.errors.size());
		assertEquals(LangResources.get("canceledByUser"), updateParent.errors.get(0));
	}

	@Test
	public void testInteractiveDownloadServerError() throws Exception {
		final TestUpdateParent updateParent = new TestUpdateParent();
		assertFalse(getNewApplicationVersionFile(updateParent, null, null, server.getBaseUrl() + "/missing.jar"));
		assertEquals(1, updateParent.errors.size());
		assertTrue(updateParent.errors.get(0).startsWith("Update error:"), updateParent.getErrorsText());
		assertFalse(downloadTempFile.exists());
	}

	@Test
	public void testInteractiveDownloadCanceled() throws Exception {
		final TestUpdateParent updateParent = new TestUpdateParent();
		updateParent.downloadStartAction = WorkerSimple::cancel;
		assertFalse(getNewApplicationVersionFile(updateParent, null, null, server.getBaseUrl() + "/TestApp.jar"));
		assertEquals(LangResources.get("canceledByUser"), updateParent.errors.get(0));
	}

	@Test
	public void testInteractiveDownloadStartedByParent() throws Exception {
		final TestUpdateParent updateParent = new TestUpdateParent();
		// Like a modal progress dialog, the parent runs the worker itself, so it must not be started again
		updateParent.downloadStartAction = WorkerSimple::run;
		assertTrue(getNewApplicationVersionFile(updateParent, null, null, server.getBaseUrl() + "/TestApp.jar"));
		assertDownloaded();
	}

	@Test
	public void testInteractiveLocalCopy() throws Exception {
		final File localUpdateFile = createLocalUpdateFile();
		final TestUpdateParent updateParent = new TestUpdateParent();
		assertTrue(getNewApplicationVersionFile(updateParent, null, null, localUpdateFile.getAbsolutePath()));
		assertDownloaded();

		Files.delete(downloadTempFile.toPath());
		assertTrue(getNewApplicationVersionFile(updateParent, null, null, "file://" + localUpdateFile.toURI().getRawPath()));
		assertDownloaded();
	}

	@Test
	public void testInteractiveLocalCopyCanceled() throws Exception {
		final File localUpdateFile = createLocalUpdateFile();
		final TestUpdateParent updateParent = new TestUpdateParent();
		updateParent.downloadStartAction = WorkerSimple::cancel;
		assertFalse(getNewApplicationVersionFile(updateParent, null, null, localUpdateFile.getAbsolutePath()));
		assertEquals(LangResources.get("canceledByUser"), updateParent.errors.get(0));
	}

	@Test
	public void testInteractiveLocalCopyOfMissingFile() {
		final TestUpdateParent updateParent = new TestUpdateParent();
		assertThrows(Exception.class, () -> getNewApplicationVersionFile(updateParent, null, null, new File(tempDirectory, "missing.jar").getAbsolutePath()));
		assertFalse(downloadTempFile.exists());
	}

	// ===== Non-interactive download =====

	@Test
	public void testNonInteractiveDownload() throws Exception {
		assertTrue(getNewNonInteractiveApplicationVersionFile(null, null, server.getBaseUrl() + "/TestApp.jar", null));
		assertDownloaded();
	}

	@Test
	public void testNonInteractiveDownloadWithProxyConfiguration() throws Exception {
		assertTrue(getNewNonInteractiveApplicationVersionFile(null, null, server.getBaseUrl() + "/TestApp.jar", new ProxyConfiguration(ProxyConfigurationType.None)));
		assertDownloaded();
	}

	@Test
	public void testNonInteractiveDownloadWithCredentials() throws Exception {
		assertTrue(getNewNonInteractiveApplicationVersionFile("alice", PASSWORD.toCharArray(), server.getBaseUrl() + "/protected.jar", null));
		assertDownloaded();
		assertEquals(2, server.getRequests().size());
		assertCredentialsOnlyInPostBody();
	}

	@Test
	public void testNonInteractiveDownloadWithCredentialsAndLegacyPlaceholders() throws Exception {
		assertTrue(getNewNonInteractiveApplicationVersionFile("alice", PASSWORD.toCharArray(), server.getBaseUrl() + LEGACY_PROTECTED_LOCATION, null));
		assertDownloaded();
		assertCredentialsOnlyInPostBody();
	}

	@Test
	public void testNonInteractiveDownloadWithoutAuthenticationSendsNoCredentials() throws Exception {
		assertTrue(getNewNonInteractiveApplicationVersionFile("alice", PASSWORD.toCharArray(), server.getBaseUrl() + "/TestApp.jar", null));
		assertDownloaded();
		assertEquals(1, server.getRequests().size());
		assertEquals("GET", server.getRequests().get(0).getMethod());
	}

	@Test
	public void testNonInteractiveDownloadMissingCredentials() {
		final String location = server.getBaseUrl() + "/protected.jar";
		assertEquals("Requiring username and password for update", assertThrows(Exception.class, () -> getNewNonInteractiveApplicationVersionFile(null, null, location, null)).getMessage());
		assertEquals("Requiring username and password for update", assertThrows(Exception.class, () -> getNewNonInteractiveApplicationVersionFile(null, "pw".toCharArray(), location, null)).getMessage());
		assertEquals("Requiring username and password for update", assertThrows(Exception.class, () -> getNewNonInteractiveApplicationVersionFile("alice", null, location, null)).getMessage());
		// Only the request without credentials was sent each time
		assertEquals(3, server.getRequests().size());
		assertCredentialsOnlyInPostBody();
		assertFalse(downloadTempFile.exists());
	}

	@Test
	public void testNonInteractiveDownloadUnauthorized() {
		final Exception exception = assertThrows(Exception.class, () -> getNewNonInteractiveApplicationVersionFile("bob", "wrong".toCharArray(), server.getBaseUrl() + "/protected.jar", null));
		assertTrue(exception.getMessage().startsWith("Update error while downloading new version:"), exception.getMessage());
		assertFalse(downloadTempFile.exists());
		// No retry with the same wrong credentials
		assertEquals(2, server.getRequests().size());
	}

	// ===== Removal of credential parameters =====

	@Test
	public void testRemoveCredentialParameters() {
		assertEquals("https://soderer.de/index.php?download=App.jar", ApplicationUpdateUtilities.removeCredentialParameters("https://soderer.de/index.php?download=App.jar&username=<username>&password=<password>"));
		assertEquals("https://soderer.de/index.php?download=App.jar", ApplicationUpdateUtilities.removeCredentialParameters("https://soderer.de/index.php?username=alice&download=App.jar&PASSWORD=secret"));
		assertEquals("https://soderer.de/index.php", ApplicationUpdateUtilities.removeCredentialParameters("https://soderer.de/index.php?username=alice&password"));
		assertEquals("https://soderer.de/App.jar", ApplicationUpdateUtilities.removeCredentialParameters("https://soderer.de/App.jar"));
		assertEquals("https://soderer.de/x?a=1&b=2#top", ApplicationUpdateUtilities.removeCredentialParameters("https://soderer.de/x?a=1&password=x&b=2#top"));
		// Former placeholders with other parameter names
		assertEquals("https://soderer.de/x?download=App.jar", ApplicationUpdateUtilities.removeCredentialParameters("https://soderer.de/x?user=<username>&download=App.jar&pw=<password>"));
		// Parameters only starting with "username" or "password" are kept
		assertEquals("https://soderer.de/x?usernameHint=1&passwords=2", ApplicationUpdateUtilities.removeCredentialParameters("https://soderer.de/x?usernameHint=1&passwords=2"));
	}

	@Test
	public void testNonInteractiveDownloadServerError() {
		final Exception exception = assertThrows(Exception.class, () -> getNewNonInteractiveApplicationVersionFile(null, null, server.getBaseUrl() + "/missing.jar", null));
		assertTrue(exception.getMessage().startsWith("Update error:"), exception.getMessage());
	}

	@Test
	public void testNonInteractiveLocalCopy() throws Exception {
		final File localUpdateFile = createLocalUpdateFile();
		assertTrue(getNewNonInteractiveApplicationVersionFile(null, null, localUpdateFile.getAbsolutePath(), null));
		assertDownloaded();
	}

	@Test
	public void testNonInteractiveLocalCopyOfMissingFile() {
		assertThrows(Exception.class, () -> getNewNonInteractiveApplicationVersionFile(null, null, new File(tempDirectory, "missing.jar").getAbsolutePath(), null));
	}

	// ===== Worker handling =====

	private static WorkerSimple<Boolean> createWorker(final Boolean result, final Exception exception) {
		return new WorkerSimple<>(null) {
			@Override
			public Boolean work() throws Exception {
				if (exception != null) {
					throw exception;
				}
				return result;
			}
		};
	}

	@Test
	public void testRunWorkerSuccess() throws Exception {
		assertTrue(runWorker(null, createWorker(Boolean.TRUE, null)));
		assertTrue(runWorker(new TestUpdateParent(), createWorker(Boolean.TRUE, null)));
	}

	@Test
	public void testRunWorkerUnsuccessful() {
		assertEquals("Download was not successful", assertThrows(Exception.class, () -> runWorker(null, createWorker(Boolean.FALSE, null))).getMessage());
	}

	@Test
	public void testRunWorkerCanceled() throws Exception {
		final WorkerSimple<Boolean> worker = createWorker(Boolean.TRUE, null);
		worker.cancel();
		assertFalse(runWorker(null, worker));
	}

	@Test
	public void testRunWorkerUserError() {
		final UserError userError = new UserError("Test user error");
		assertSame(userError, assertThrows(UserError.class, () -> runWorker(null, createWorker(null, userError))));
	}

	@Test
	public void testRunWorkerError() {
		final Exception error = new Exception("Test error");
		final ExecutionException executionException = assertThrows(ExecutionException.class, () -> runWorker(null, createWorker(null, error)));
		assertSame(error, executionException.getCause());
	}

	@Test
	public void testWorkerParentAdapter() throws Exception {
		final WorkerParentSimple adapterWithoutParent = (WorkerParentSimple) TestHelper.invokeStatic(ApplicationUpdateUtilities.class, "createWorkerParentAdapter", new Class<?>[] { ApplicationUpdateParent.class }, (Object) null);
		adapterWithoutParent.receiveUnlimitedProgressSignal();
		adapterWithoutParent.receiveProgressSignal(LocalDateTime.now(), 10, 5, "B");
		adapterWithoutParent.receiveDoneSignal(LocalDateTime.now(), LocalDateTime.now(), 10, "B", null);
		adapterWithoutParent.changeTitle("title");
		assertTrue(adapterWithoutParent.cancel());

		final TestUpdateParent updateParent = new TestUpdateParent();
		final WorkerParentSimple adapter = (WorkerParentSimple) TestHelper.invokeStatic(ApplicationUpdateUtilities.class, "createWorkerParentAdapter", new Class<?>[] { ApplicationUpdateParent.class }, updateParent);
		adapter.receiveUnlimitedProgressSignal();
		adapter.receiveProgressSignal(LocalDateTime.now(), 10, 5, "B");
		adapter.receiveDoneSignal(LocalDateTime.now(), LocalDateTime.now(), 10, "B", null);
		adapter.changeTitle("title");
		assertTrue(adapter.cancel());
		assertEquals(1, updateParent.progressCount);
		assertEquals(1, updateParent.downloadEndCount);
	}
}

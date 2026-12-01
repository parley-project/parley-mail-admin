package us.bringardner.parley.mail.admin.web;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import us.bringardner.parley.core.BuildInfo;
import us.bringardner.parley.mail.admin.AdminApp;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.mail.admin.AdminHome;

/**
 * Starts the mail suite when the web application starts, and stops it when it stops (undeployed,
 * reloaded or the container shuts down). The admin home and the settings folder come from the
 * {@code parley.mail.admin.home} and {@code parley.mail.admin.settingsDirectory} system properties or
 * context parameters (see {@link AdminHome}).
 */
public class AdminContextListener implements ServletContextListener {

	/** The servlet context attribute holding the {@link AdminApp}. */
	public static final String APP = AdminApp.class.getName();

	@Override
	public void contextInitialized(ServletContextEvent event) {
		ServletContext ctx = event.getServletContext();
		// in code rather than web.xml's <cookie-config><attribute>, which Eclipse WTP's descriptor model can't read
		ctx.getSessionCookieConfig().setAttribute("SameSite", "Strict");
		// before the first FileSource is made: the Parley loggers write to the Logs page too
		AdminApp.installLogger();
		FileSource home = null;
		try {
			home = AdminHome.defaultDirectory(ctx.getInitParameter(AdminHome.HOME_PROPERTY));
			FileSource settings = AdminHome.defaultSettingsDirectory(home, ctx.getInitParameter(AdminHome.SETTINGS_PROPERTY));
			AdminApp app = AdminApp.start(home, settings);
			ctx.setAttribute(APP, app);
			ctx.log("Parley mail admin started; home " + app.getHome().getDirectory().getPath() + ", settings in "
					+ app.getHome().getSettingsDirectory().getPath());
			// the commit and version of the admin and of every Parley jar in the war, so a mixed deployment shows in the log
			ctx.log(BuildInfo.versionReport("parley-mail-admin"));
		} catch (Exception e) {
			ctx.log("Parley mail admin can't start (home " + (home == null ? "?" : home.getPath()) + ")", e);
			throw new IllegalStateException("Parley mail admin can't start: " + e.getMessage(), e);
		}
	}

	@Override
	public void contextDestroyed(ServletContextEvent event) {
		Object app = event.getServletContext().getAttribute(APP);
		if (app instanceof AdminApp) {
			((AdminApp) app).close();
		}
		event.getServletContext().removeAttribute(APP);
	}
}

package com.zendesk.maxwell.monitoring;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zendesk.maxwell.MaxwellContext;
import com.zendesk.maxwell.MaxwellMysqlConfig;
import com.zendesk.maxwell.heal.HealResult;
import com.zendesk.maxwell.heal.HealService;
import com.zendesk.maxwell.util.C3P0ConnectionPool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URISyntaxException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP endpoint exposing the maxwell-heal recovery operations (see the
 * "Maxwell Purged GTID Crashloop" runbook).
 *
 * GET  {prefix}/heal?op=gtid-purge            -> dry-run report (also op=bump)
 * POST {prefix}/heal?op=gtid-purge&amp;apply=true -> apply, then shut maxwell down
 *      so the pod restarts with the healed position.
 * POST {prefix}/heal?op=bump&amp;apply=true[&amp;uuid=UUID&amp;inc=N]
 */
public class HealServlet extends HttpServlet {
	private static final Logger LOGGER = LoggerFactory.getLogger(HealServlet.class);
	private static final ObjectMapper mapper = new ObjectMapper();

	private final MaxwellContext context;
	private final C3P0ConnectionPool schemaPool;
	private final C3P0ConnectionPool replicationPool;

	public HealServlet(MaxwellContext context) {
		this.context = context;
		this.schemaPool = buildPool(context.getConfig().maxwellMysql, context.getConfig().databaseName, "schema");
		this.replicationPool = buildPool(context.getConfig().replicationMysql, null, "replication");
	}

	private C3P0ConnectionPool buildPool(MaxwellMysqlConfig mysql, String database, String name) {
		try {
			mysql.database = database;
			return new C3P0ConnectionPool(mysql.getConnectionURI(true), mysql.user, mysql.password);
		} catch (URISyntaxException e) {
			throw new RuntimeException("unable to build " + name + " jdbc connection URI", e);
		}
	}

	private void handle(HttpServletRequest req, HttpServletResponse resp, boolean apply) throws IOException {
		resp.setContentType("application/json");
		Map<String, Object> out = new LinkedHashMap<>();

		String op = req.getParameter("op");
		if (op == null)
			op = "gtid-purge";

		if (!op.equals("gtid-purge") && !op.equals("bump")) {
			send(resp, HttpServletResponse.SC_BAD_REQUEST, error("unknown op '" + op + "'; expected gtid-purge or bump"));
			return;
		}

		try (Connection schemaConnection = schemaPool.getConnection();
			Connection replicationConnection = replicationPool.getConnection()) {

			HealService service = new HealService(schemaConnection, replicationConnection, context.getConfig().databaseName);
			HealResult result;

			switch (op) {
				case "gtid-purge":
					result = service.gtidPurge(apply);
					break;
				case "bump":
					result = service.bump(req.getParameter("uuid"), parseInc(req), apply);
					break;
				default:
					throw new IllegalStateException("unreachable");
			}

			out.put("op", result.operation);
			out.put("applied", result.applied);
			out.put("skipped", result.skipped);
			out.put("gtid_set_before", result.previousGtidSet);
			out.put("gtid_set_after", result.newGtidSet);
			out.put("message", result.message);

			if (apply && result.applied) {
				out.put("shutting_down", true);
				send(resp, HttpServletResponse.SC_OK, out);
				LOGGER.info("MAXWELL-HEAL applied via HTTP; terminating maxwell so it restarts healed");
				context.terminate();
			} else {
				send(resp, HttpServletResponse.SC_OK, out);
			}
		} catch (SQLException | IllegalArgumentException | IllegalStateException e) {
			LOGGER.error("MAXWELL-HEAL failed: " + e.getMessage(), e);
			send(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, error(e.getMessage()));
		}
	}

	private long parseInc(HttpServletRequest req) {
		String inc = req.getParameter("inc");
		if (inc == null)
			return 1;
		return Long.parseLong(inc);
	}

	private Map<String, Object> error(String message) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("error", message);
		return m;
	}

	private void send(HttpServletResponse resp, int status, Map<String, Object> body) throws IOException {
		resp.setStatus(status);
		try (PrintWriter writer = resp.getWriter()) {
			writer.println(mapper.writeValueAsString(body));
		}
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
		handle(req, resp, false);
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
		boolean apply = "true".equalsIgnoreCase(req.getParameter("apply"));
		handle(req, resp, apply);
	}
}

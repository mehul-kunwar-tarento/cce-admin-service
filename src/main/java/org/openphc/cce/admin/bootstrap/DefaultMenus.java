package org.openphc.cce.admin.bootstrap;

import java.util.List;

/**
 * The menus every environment starts with: the 10 sidebar pages of cce-insights-ui and its 2 drill-down pages
 * (docs/data-dictionary.md §2.1). Seeded into Keycloak by MenuSeedRunner.
 */
public final class DefaultMenus {

	/** One default menu. icon and parentKey are null when there is none. */
	public record DefaultMenu(String key, String label, String path, String icon, String type, String parentKey,
			int sortOrder) {
	}

	public static final List<DefaultMenu> ALL = List.of(
			new DefaultMenu("dashboard", "Dashboard", "/", "ChartBarIcon", "NAV", null, 10),
			new DefaultMenu("compliance", "Compliance", "/compliance", "ClipboardDocumentCheckIcon", "NAV", null, 20),
			new DefaultMenu("facilities", "Facilities", "/facilities", "BuildingOffice2Icon", "NAV", null, 30),
			new DefaultMenu("practitioners", "Practitioners", "/practitioners", "UserGroupIcon", "NAV", null, 40),
			new DefaultMenu("deviations", "Deviations", "/deviations", "ExclamationTriangleIcon", "NAV", null, 50),
			new DefaultMenu("patients", "Patients", "/compliance/patients", "ClipboardDocumentCheckIcon", "NAV", null,
					60),
			new DefaultMenu("intelligence", "Intelligence", "/intelligence", "BoltIcon", "NAV", null, 70),
			new DefaultMenu("events", "Events", "/events", "SignalIcon", "NAV", null, 80),
			new DefaultMenu("ingestion", "Ingestion", "/ingestion", "CogIcon", "NAV", null, 90),
			new DefaultMenu("exports", "Exports", "/exports", "ArrowDownTrayIcon", "NAV", null, 100),
			// Drill-down pages: no sidebar entry, so no icon; sortOrder right after the parent's
			new DefaultMenu("protocol-detail", "Protocol analytics", "/compliance/protocols/:id", null, "DETAIL",
					"compliance", 21),
			new DefaultMenu("patient-detail", "Patient detail", "/compliance/patients/:id", null, "DETAIL", "patients",
					61));

	private DefaultMenus() {
	}
}

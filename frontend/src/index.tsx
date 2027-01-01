// The single build: every application in one page. It is what `npm start` serves and what the present server runs.
import {mount} from "@/apps/mount";
import {siteRoutes} from "@/apps/site/routes";
import {portalRoutes} from "@/apps/portal/routes";
import {adminRoutes} from "@/apps/admin/routes";

mount(<>{siteRoutes}{adminRoutes}{portalRoutes}</>);

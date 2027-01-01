import {mount} from "../mount";
import {portalRoutes} from "./routes";
import {lostRoute} from "../lost";

mount(<>{portalRoutes}{lostRoute}</>, "portal");

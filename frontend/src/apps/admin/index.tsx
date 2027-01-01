import {mount} from "../mount";
import {adminRoutes} from "./routes";
import {lostRoute} from "../lost";

mount(<>{adminRoutes}{lostRoute}</>, "admin");

// One fixed order for every global stylesheet. Later rules win, so a style must not move
// into a part that loads on demand: the page would look different after the first visit there.
import "@/index.css";
import "@/collaboration/team.css";
import "@/collaboration/room.css";
import "@/collaboration/certification-workspace.css";
import "@/App.css";
import "@/enterprise.css";
import "@/theme/studio.css";
import "@/energy/energy.css";
import "@/workspace/profile.css";
import "@/workspace/workspace.css";
import "@/workspace/consumption.css";
import "@/workspace/preferences.css";
import "@/workspace/overview.css";
import "@/theme/software-theme.css";
import "@/theme/foundation.css";
import "@/theme/panels.css";
import "@/theme/look.css";

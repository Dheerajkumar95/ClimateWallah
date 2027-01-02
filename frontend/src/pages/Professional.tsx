import React from "react";
import {Link} from "react-router-dom";
import {ArrowRight, BadgeCheck, CheckCircle2, ClipboardCheck, Gauge, LogIn, MailCheck, UserPlus} from "lucide-react";
import {Seo} from "@/components/site/Seo";
import {Reveal, Stagger, StaggerItem} from "@/components/site/Reveal";
import {Overline} from "@/components/site/Bits";

const ROLES = [
  {id: "reviewer", title: "Reviewer", Icon: ClipboardCheck, to: "/portal/reviewer-register", action: "Apply as a Reviewer",
    text: "Review green building projects and their evidence before they go to the rating authority.",
    points: ["Check evidence and points for each requirement", "Ask the client for corrections in one place", "Suited to green building and certification experts"]},
  {id: "auditor", title: "Energy Auditor", Icon: Gauge, to: "/portal/auditor-register", action: "Apply as an Energy Auditor",
    text: "Examine building energy data, visit sites and prepare reliable energy audit reports.",
    points: ["Work with electricity bills, equipment and site data", "Prepare and sign audit reports", "Suited to qualified energy and electrical professionals"]},
];
const STEPS = [
  {title: "Create your account", text: "Choose your role, fill in your profile and confirm your email with a code.", Icon: UserPlus},
  {title: "Send your details", text: "Add your identity and qualification documents for verification.", Icon: MailCheck},
  {title: "Get approved", text: "Our team checks your application and informs you by email.", Icon: BadgeCheck},
  {title: "Sign in and work", text: "Use the same login every time to see your assigned work.", Icon: LogIn},
];

/** The entrance for reviewers and energy auditors: sign in, or apply for a new account. */
export default function Professional() {
  return <div data-testid="professional-page">
    <Seo title="For Professionals" description="Sign in or apply as a reviewer or energy auditor at ClimateWallah." path="/professional"/>
    <section className="pt-36 pb-16 bg-deep-forest-green text-off-white">
      <div className="max-w-[1400px] mx-auto px-6 md:px-12"><Reveal>
        <Overline className="text-light-mint">For Professionals</Overline>
        <h1 className="mt-5 text-4xl md:text-6xl font-serif max-w-4xl leading-[1.08]">Work with us as a reviewer or energy auditor</h1>
        <p className="mt-6 max-w-2xl text-lg text-light-mint/85 leading-relaxed">Already approved? Sign in to your workspace. New here? Choose your role below and apply.</p>
        <div className="mt-8 flex flex-wrap gap-3">
          <Link to="/portal/login" data-testid="professional-login" className="inline-flex items-center gap-2 rounded-full bg-off-white px-6 py-3 text-sm font-semibold text-deep-forest-green hover:bg-light-mint transition-colors"><LogIn className="h-4 w-4"/> Professional login</Link>
          <a href="#apply" className="inline-flex items-center gap-2 rounded-full border border-off-white/60 px-6 py-3 text-sm font-semibold hover:bg-off-white/10 transition-colors">Apply for an account <ArrowRight className="h-4 w-4"/></a>
        </div>
      </Reveal></div>
    </section>

    <section id="apply" className="py-20 scroll-mt-20">
      <div className="max-w-[1400px] mx-auto px-6 md:px-12">
        <h2 className="text-3xl md:text-4xl font-serif text-deep-forest-green">Choose your role</h2>
        <p className="mt-3 max-w-2xl text-charcoal/75">One email address can have one role, so please choose the one that fits your work.</p>
        <Stagger className="mt-10 grid md:grid-cols-2 gap-6">
          {ROLES.map(({id, title, Icon, to, action, text, points}) => <StaggerItem key={id}>
            <article className="flex h-full flex-col rounded-2xl border border-black/5 bg-white p-7 md:p-9">
              <span className="flex h-12 w-12 items-center justify-center rounded-xl bg-light-mint text-deep-forest-green"><Icon className="h-6 w-6"/></span>
              <h3 className="mt-5 text-2xl md:text-3xl text-deep-forest-green">{title}</h3>
              <p className="mt-3 text-charcoal/80 leading-relaxed">{text}</p>
              <ul className="mt-5 mb-8 space-y-2.5 text-sm text-charcoal/80">{points.map(point => <li key={point} className="flex gap-2.5"><CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0 text-deep-forest-green"/>{point}</li>)}</ul>
              <Link to={to} data-testid={`apply-${id}`} className="mt-auto inline-flex items-center justify-center gap-2 self-start rounded-full bg-deep-forest-green px-6 py-3 text-sm font-semibold text-off-white hover:bg-natural-green hover:text-deep-forest-green transition-colors">{action} <ArrowRight className="h-4 w-4"/></Link>
            </article>
          </StaggerItem>)}
        </Stagger>
      </div>
    </section>

    <section className="pb-24">
      <div className="max-w-[1400px] mx-auto px-6 md:px-12">
        <h2 className="text-3xl md:text-4xl font-serif text-deep-forest-green">How it works</h2>
        <ol className="mt-10 grid sm:grid-cols-2 lg:grid-cols-4 gap-x-6 gap-y-10">
          {STEPS.map(({title, text, Icon}, n) => <li key={title} className="border-t-2 border-deep-forest-green/20 pt-5">
            <div className="flex items-center gap-3 text-deep-forest-green"><Icon className="h-5 w-5"/><span className="text-sm font-semibold">Step {n + 1}</span></div>
            <h3 className="mt-3 text-xl text-deep-forest-green">{title}</h3>
            <p className="mt-2 text-sm text-charcoal/75 leading-relaxed">{text}</p>
          </li>)}
        </ol>
      </div>
    </section>
  </div>;
}

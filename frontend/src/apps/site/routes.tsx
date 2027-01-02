import React from "react";
import { Route } from "react-router-dom";
import { PublicLayout } from "@/components/site/PublicLayout";
import Home from "@/pages/Home";

// Only the public shell and the home page belong to the first download. Everything else loads with its address.
const VerifyEnergyReview = React.lazy(() => import("@/pages/VerifyEnergyReview"));
const About = React.lazy(() => import("@/pages/About"));
const Professional = React.lazy(() => import("@/pages/Professional"));
const Services = React.lazy(() => import("@/pages/Services"));
const ServiceDetail = React.lazy(() => import("@/pages/ServiceDetail"));
const Projects = React.lazy(() => import("@/pages/Projects"));
const ProjectDetail = React.lazy(() => import("@/pages/ProjectDetail"));
const Team = React.lazy(() => import("@/pages/Team"));
const Blog = React.lazy(() => import("@/pages/Blog"));
const BlogDetail = React.lazy(() => import("@/pages/BlogDetail"));
const Contact = React.lazy(() => import("@/pages/Contact"));
const Legal = React.lazy(() => import("@/pages/Legal"));
const Capability = React.lazy(() => import("@/pages/Capability"));
const Book = React.lazy(() => import("@/pages/Book"));
const CertificationFinder = React.lazy(() => import("@/pages/CertificationFinder"));
const Assessment = React.lazy(() => import("@/pages/Assessment"));
const Industries = React.lazy(() => import("@/pages/Industries"));
const IndustryDetail = React.lazy(() => import("@/pages/IndustryDetail"));
const Resources = React.lazy(() => import("@/pages/Resources"));
const Events = React.lazy(() => import("@/pages/Events"));
const GHGCalculator = React.lazy(() => import("@/pages/GHGCalculator"));
const NotFound = React.lazy(() => import("@/pages/NotFound"));

export const siteRoutes = <>
  <Route element={<PublicLayout />}>
    <Route path="/" element={<Home />} />
    <Route path="/about" element={<About />} />
    <Route path="/professional" element={<Professional />} />
    <Route path="/services" element={<Services />} />
    <Route path="/services/:slug" element={<ServiceDetail />} />
    <Route path="/projects" element={<Projects />} />
    <Route path="/projects/:slug" element={<ProjectDetail />} />
    <Route path="/team" element={<Team />} />
    <Route path="/blog" element={<Blog />} />
    <Route path="/blog/:slug" element={<BlogDetail />} />
    <Route path="/contact" element={<Contact />} />
    <Route path="/capability-profile" element={<Capability />} />
    <Route path="/book" element={<Book />} />
    <Route
      path="/certification-finder"
      element={<CertificationFinder />}
    />
    <Route path="/assessment" element={<Assessment />} />
    <Route path="/industries" element={<Industries />} />
    <Route path="/industries/:slug" element={<IndustryDetail />} />
    <Route path="/resources" element={<Resources />} />
    <Route path="/events" element={<Events />} />
    <Route
      path="/tools/ghg-calculator"
      element={<GHGCalculator />}
    />
    <Route path="/legal/:slug" element={<Legal />} />
    <Route path="*" element={<NotFound />} />
  </Route>
  <Route path="/energy/verify/:rid" element={<VerifyEnergyReview />} />
</>;

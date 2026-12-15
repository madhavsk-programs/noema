# doctor-web

The doctor dashboard: plain HTML, CSS and JavaScript in `app/`, with no build step and no npm. The backend serves it at
**http://localhost:8000/doctor/**, so it works offline on the venue Wi-Fi.

- **Patients**: every baby linked to the signed-in doctor, sorted by who needs attention. The score comes from open urgent alerts, recent health alerts, fever, prescriptions waiting for approval, missed doses, overdue vaccines, growth flags and late milestones, and each reason is listed. It refreshes every 30 s.
- **One baby**:
  - Overview: why the baby is on the list, temperatures and symptoms (with photos), 30-day charts of sleep, crying, temperature and wet diapers, and alerts.
  - Medicines: approve scanned prescriptions, then edit or stop them. A change reaches the caregiver's phone within seconds, as a live notice plus a push in their language. The tab also shows doses given over the last 7 days.
  - Growth: WHO centile charts.
  - Vaccines and Milestones.
- **Report**: a 7- or 30-day pre-visit PDF, plus a share link that works for 7 days without a login. The family app shares the PDF or the link on WhatsApp.
- **Nearest children's hospital**: opens a map search.

Accessibility: keyboard focus outlines, a skip link, headings, live regions for updates, and text descriptions on every chart.

Sign in with the demo doctor `dr.mehta@noema.demo`. The password is in `demo/out/demo_credentials.json`.

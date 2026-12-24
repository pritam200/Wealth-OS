#!/usr/bin/env python3
"""Create the local demo/test account and fill it through the app's own API.

LOCAL TESTING ONLY. Run it against a backend started on a throwaway database with sign-up codes
logged instead of mailed, e.g.:

    SPRING_PROFILES_ACTIVE=local DB_PORT=5434 DB_SSLMODE=disable MAIL_HOST= OTP_DEV_LOG_CODE=true ./start.sh \
        > /tmp/backend-test.log 2>&1 &
    tools/demo-account.py --log /tmp/backend-test.log

Every figure below is made-up sample input for the demo user, entered exactly as a person would
through the app's forms; nothing here is read by, or shipped with, the application itself.
Re-running skips sign-up when the account exists and only adds data to an empty account;
--reset deletes the demo account (and only it) through the app's own delete-account endpoint first.
"""
import argparse
import datetime as dt
import json
import re
import sys
import time
import urllib.error
import urllib.request

EMAIL = "demo@marketai.test"
PASSWORD = "Demo@12345"
NAME = "Demo Tester"


def call(base, method, path, body=None, token=None):
    req = urllib.request.Request(base + path, method=method,
                                 data=None if body is None else json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json",
                                          **({"Authorization": f"Bearer {token}"} if token else {})})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            raw = r.read()
            return r.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, raw.decode(errors="replace")


def must(result, what):
    status, body = result
    if status >= 300:
        sys.exit(f"{what} failed: HTTP {status} {body}")
    return body


def sign_up(base, log_path):
    must(call(base, "POST", "/api/auth/register/otp/request", {"email": EMAIL}), "Requesting a sign-up code")
    code = None
    for _ in range(20):
        with open(log_path, encoding="utf-8", errors="replace") as f:
            found = re.findall(rf"sign-up code for {re.escape(EMAIL)} is (\d{{6}})", f.read())
        if found:
            code = found[-1]
            break
        time.sleep(0.5)
    if not code:
        sys.exit("No sign-up code in the log: start the backend with MAIL_HOST= OTP_DEV_LOG_CODE=true")
    verified = must(call(base, "POST", "/api/auth/register/otp/verify", {"email": EMAIL, "code": code}), "Verifying the code")
    token = verified.get("verificationToken") or verified.get("token")
    return must(call(base, "POST", "/api/auth/register",
                     {"name": NAME, "email": EMAIL, "password": PASSWORD, "otpVerificationToken": token}), "Registering")


def seed(base, token):
    today = dt.date.today()
    day = lambda offset: (today + dt.timedelta(days=offset)).isoformat()
    months_ago = lambda m, d=5: (today.replace(day=1) - dt.timedelta(days=30 * m)).replace(day=d).isoformat()
    post = lambda path, body, what: must(call(base, "POST", path, body, token), what)

    portfolios = must(call(base, "GET", "/api/portfolios", token=token), "Listing portfolios")
    pid = portfolios[0]["id"] if portfolios else post("/api/portfolios", {"name": "My Portfolio"}, "Creating a portfolio")["id"]

    stocks = [
        ("RELIANCE.NS", "Reliance Industries", 40, 1150.0, months_ago(20), "Zerodha"),
        ("TCS.NS", "Tata Consultancy Services", 15, 2900.0, months_ago(16), "Zerodha"),
        ("HDFCBANK.NS", "HDFC Bank", 60, 820.0, months_ago(14), "Groww"),
        ("INFY.NS", "Infosys", 50, 1180.0, months_ago(11), "Groww"),
        ("ITC.NS", "ITC", 200, 310.0, months_ago(9), "Zerodha"),
        ("LT.NS", "Larsen & Toubro", 12, 3600.0, months_ago(6), "Zerodha"),
    ]
    for sym, name, qty, price, date, broker in stocks:
        post(f"/api/portfolios/{pid}/holdings",
             {"symbol": sym, "name": name, "quantity": qty, "price": price, "transactionDate": date, "broker": broker},
             f"Adding {name}")

    funds = [
        ("Parag Parikh Flexi Cap Fund - Direct Growth", 1850.5, 62.10, months_ago(24)),
        ("Nippon India Small Cap Fund - Direct Growth", 920.0, 118.40, months_ago(18)),
        ("HDFC Index Fund Nifty 50 Plan - Direct Growth", 1400.0, 190.25, months_ago(15)),
        ("ICICI Prudential Corporate Bond Fund - Direct Growth", 4200.0, 26.80, months_ago(12)),
    ]
    for name, units, nav, date in funds:
        post(f"/api/portfolios/{pid}/holdings",
             {"symbol": "MF_" + re.sub(r"\s+", "_", name).upper()[:20] + ".MF", "name": name, "quantity": units,
              "price": nav, "transactionDate": date, "broker": "Groww"},
             f"Adding {name}")

    post("/api/recurring-investments", {"type": "SIP", "frequency": "MONTHLY", "label": "Parag Parikh Flexi Cap SIP",
                                        "amount": 15000, "startDate": months_ago(24, 5)}, "Adding a SIP")
    post("/api/recurring-investments", {"type": "SIP", "frequency": "MONTHLY", "label": "Nifty 50 Index SIP",
                                        "amount": 10000, "startDate": months_ago(15, 10)}, "Adding a SIP")

    post("/api/tracking/fd", {"bank": "SBI", "principal": 300000, "rate": 7.1, "compounding": "QUARTERLY",
                              "autoRenew": False, "startDate": months_ago(8), "maturityDate": day(200)}, "Adding an FD")
    post("/api/tracking/loan", {"name": "Car loan", "type": "CAR", "emi": 18400, "outstanding": 620000,
                                "rate": 9.2, "remainingMonths": 40}, "Adding a loan")
    post("/api/tracking/other", {"name": "Gold coins", "category": "GOLD", "value": 180000, "asOf": day(-10)}, "Adding gold")
    post("/api/tracking/epf", {"employer": "Demo Employer", "currentBalance": 640000, "monthlyContribution": 7200,
                               "rate": 8.25, "asOfDate": day(-20)}, "Adding EPF")

    for card in [
        {"catalogName": "HDFC Regalia Gold", "name": "HDFC Regalia Gold", "issuer": "HDFC", "lastFour": "4821",
         "billingDay": 12, "dueDay": 1, "creditLimit": 500000, "pointsBalance": 18250},
        {"catalogName": "SBI Cashback", "name": "SBI Cashback", "issuer": "SBI", "lastFour": "1907",
         "billingDay": 20, "dueDay": 9, "creditLimit": 250000},
        {"catalogName": "Amazon Pay ICICI", "name": "Amazon Pay ICICI", "issuer": "ICICI", "lastFour": "6630",
         "billingDay": 3, "dueDay": 21, "creditLimit": 300000},
    ]:
        post("/api/cards", card, f"Adding {card['name']}")

    for m in range(3):
        post("/api/income", {"description": "Salary", "amount": 175000, "source": "Salary",
                             "incomeDate": months_ago(m, 1)}, "Adding salary")
    post("/api/income", {"description": "ITC dividend", "amount": 1250, "source": "Dividend",
                         "incomeDate": day(-18), "symbol": "ITC.NS"}, "Adding a dividend")

    expenses = [
        ("House rent", 35000, "Bills", 0, "Landlord", "UPI"),
        ("BigBasket order", 3120, "Groceries", 2, "BigBasket", "CREDIT_CARD"),
        ("Swiggy dinner", 640, "Food Delivery", 1, "Swiggy", "CREDIT_CARD"),
        ("Amazon order", 2499, "Shopping", 3, "Amazon", "CREDIT_CARD"),
        ("Indian Oil fuel", 2000, "Fuel", 5, "Indian Oil", "CREDIT_CARD"),
        ("Electricity bill", 2350, "Bills", 7, "BESCOM", "UPI"),
        ("Zomato lunch", 420, "Food Delivery", 8, "Zomato", "UPI"),
        ("DMart groceries", 4380, "Groceries", 12, "DMart", "DEBIT_CARD"),
        ("Myntra order", 1899, "Shopping", 15, "Myntra", "CREDIT_CARD"),
        ("Airtel postpaid", 999, "Bills", 18, "Airtel", "UPI"),
        ("Movie tickets", 760, "Entertainment", 20, "BookMyShow", "CREDIT_CARD"),
        ("Pharmacy", 1140, "Medical", 24, "Apollo Pharmacy", "UPI"),
    ]
    for desc, amount, cat, ago, merchant, method in expenses:
        post("/api/expenses", {"description": desc, "amount": amount, "category": cat, "expenseDate": day(-ago),
                               "merchant": merchant, "paymentMethod": method, "confirmSeparate": True},
             f"Adding {desc}")

    post("/api/goals", {"name": "Emergency fund", "category": "EMERGENCY", "targetAmount": 600000,
                        "currentSaved": 300000, "monthlyContribution": 20000, "expectedReturn": 7,
                        "targetDate": day(365)}, "Adding a goal")
    post("/api/goals", {"name": "House down payment", "category": "HOUSE", "targetAmount": 3000000,
                        "currentSaved": 850000, "monthlyContribution": 40000, "expectedReturn": 11,
                        "targetDate": day(365 * 4)}, "Adding a goal")

    call(base, "POST", "/api/portfolios/recalculate", {}, token)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base", default="http://localhost:8080")
    ap.add_argument("--log", default="/tmp/backend-test.log", help="backend log holding the dev sign-up code")
    ap.add_argument("--reset", action="store_true", help="delete the demo account and create it again")
    args = ap.parse_args()

    if args.reset:
        status, auth = call(args.base, "POST", "/api/auth/login", {"email": EMAIL, "password": PASSWORD})
        if status < 300:
            must(call(args.base, "DELETE", "/api/auth/account", {"password": PASSWORD}, auth["accessToken"]),
                 "Deleting the demo account")
            print(f"Deleted {EMAIL}")

    status, auth = call(args.base, "POST", "/api/auth/login", {"email": EMAIL, "password": PASSWORD})
    if status >= 300:
        auth = sign_up(args.base, args.log)
        print(f"Created {EMAIL}")
    token = auth["accessToken"]

    portfolios = must(call(args.base, "GET", "/api/portfolios", token=token), "Listing portfolios")
    has_holdings = any(must(call(args.base, "GET", f"/api/portfolios/{p['id']}/summary", token=token), "Reading a portfolio")
                       .get("holdings") for p in portfolios)
    if has_holdings:
        print("The demo account already has data; nothing added.")
    else:
        seed(args.base, token)
        print("Added sample holdings, SIPs, deposits, a loan, cards, income, expenses and goals.")
    print(f"Sign in with {EMAIL} / {PASSWORD}")


if __name__ == "__main__":
    main()

import XCTest
@testable import Hopi

final class EventsTests: XCTestCase {
    private let line = Data("""
    {"type":"event","seq":7,"time":1000,"provider":"ga4","name":"purchase","params":{"value":19.9,"first":true,"count":1,"coupon":null,
    "items":[{"sku":"A-1","quantity":2}],"empty":{}},"extras":{"session_id":"s-1","api_key":"<redacted>"},"partial":true}
    """.utf8)

    func testDecodesTheBridgesLineWithEveryValue() throws {
        let event = try JSONDecoder().decode(AnalyticsEvent.self, from: line)
        XCTAssertEqual(event.seq, 7)
        XCTAssertEqual(event.partial, true)
        XCTAssertEqual(AnalyticsEvent.rows(event.params).map { "\($0.key)=\($0.value)" },
                       ["count=1", "coupon=null", "empty={}", "first=true", "items[0].quantity=2", "items[0].sku=A-1", "value=19.9"])
        XCTAssertEqual(AnalyticsEvent.rows(event.extras).map { "\($0.key)=\($0.value)" }, ["api_key=<redacted>", "session_id=s-1"])
    }

    func testTheFilterReadsNameProviderAndValues() throws {
        let event = try JSONDecoder().decode(AnalyticsEvent.self, from: line)
        for query in ["", "PURCH", "ga4", "a-1", "session_id=s-1"] { XCTAssertTrue(event.matches(query), query) }
        XCTAssertFalse(event.matches("refund"))
    }
}

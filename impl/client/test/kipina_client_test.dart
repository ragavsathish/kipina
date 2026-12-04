import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:kipina_client/cljd-out/kipina/client/main.dart' as app;

void main() {
  testWidgets('Desktop 1320x840 renders PiAppHeader, Voice dock, and switches phases & tabs with zero overflow',
      (WidgetTester tester) async {
    tester.view.physicalSize = const Size(1320, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    await tester.pumpWidget(app.kipina_app());
    await tester.pumpAndSettle();

    expect(find.text('Kipinä'), findsAtLeastNWidgets(1));
    expect(find.text('READY'), findsOneWidget);
    expect(find.text('Start when you are ready'), findsOneWidget);
    expect(find.text('Start conversation'), findsOneWidget);

    // Explicit voice start -> LISTENING -> Mute -> MUTED -> Stop voice -> STOPPED
    await tester.tap(find.text('Start conversation'));
    await tester.pumpAndSettle();
    expect(find.text('LISTENING'), findsOneWidget);

    await tester.tap(find.text('Mute'));
    await tester.pumpAndSettle();
    expect(find.text('MUTED'), findsOneWidget);

    await tester.tap(find.text('Stop voice'));
    await tester.pumpAndSettle();
    expect(find.text('STOPPED'), findsOneWidget);

    // Switch to Chat and Tasks
    await tester.tap(find.text('Chat'));
    await tester.pumpAndSettle();
    expect(find.text('Send'), findsOneWidget);

    await tester.tap(find.text('Tasks'));
    await tester.pumpAndSettle();
    expect(find.text('Admit task'), findsOneWidget);

    await tester.tap(find.text('Knowledge'));
    await tester.pumpAndSettle();
    expect(find.text('Journal & knowledge'), findsOneWidget);
    expect(find.text('PROPOSED'), findsOneWidget);

    await tester.tap(find.text('Approve'));
    await tester.pumpAndSettle();
    expect(find.text('CONFIRMED'), findsOneWidget);
    expect(find.text('Alberto Brandolini'), findsOneWidget);

    await tester.tap(find.text('Briefing'));
    await tester.pumpAndSettle();
    expect(find.text('Catch me up'), findsOneWidget);
    expect(find.text('Chad Fowler'), findsOneWidget);
    expect(find.text('Sami'), findsOneWidget);
  });

  testWidgets('Mobile 390x844 renders compact icon header, Voice dock, and Briefing with zero overflow',
      (WidgetTester tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    await tester.pumpWidget(app.kipina_app());
    await tester.pumpAndSettle();

    expect(find.text('Kipinä'), findsAtLeastNWidgets(1));
    expect(find.text('Start voice'), findsOneWidget);

    await tester.tap(find.byIcon(Icons.auto_stories_outlined));
    await tester.pumpAndSettle();
    expect(find.text('Catch me up'), findsOneWidget);
    expect(find.text('Chad Fowler'), findsOneWidget);
  });
}

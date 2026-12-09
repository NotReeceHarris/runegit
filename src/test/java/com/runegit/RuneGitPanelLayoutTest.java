package com.runegit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.runegit.data.Models.DaySummary;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Lays the side panel out at RuneLite's real sidebar width and checks (a) nothing overflows to the right, which is what
 * clipped text and buttons look like in the client, and (b) the stats are at the top and the sync block at the bottom.
 * Set RUNEGIT_PANEL_PNG to a file path to also get a picture.
 */
public class RuneGitPanelLayoutTest
{
	private static final String LONG_PATH = "C:\\Users\\someone-with-a-long-name\\.runelite\\plugin-data\\runegit\\data";
	private static final String LONG_STATUS = "Last sync 10:17:31: Pushed 3 file(s) to SomeVeryLongAccountName/osrs-data@main (491773c)";
	private static final int SIDEBAR_WIDTH = PluginPanel.PANEL_WIDTH + PluginPanel.SCROLLBAR_WIDTH;

	@BeforeClass
	public static void headless()
	{
		System.setProperty("java.awt.headless", "true");
	}

	private static RuneGitPanel build(String path, String status) throws Exception
	{
		RuneGitPanel[] holder = new RuneGitPanel[1];
		SwingUtilities.invokeAndWait(() ->
		{
			holder[0] = new RuneGitPanel(new RuneGitPanel.Actions()
			{
				@Override
				public void syncNow()
				{
				}

				@Override
				public void testConnection()
				{
				}

				@Override
				public void forceResync()
				{
				}
			}, path);
			DaySummary d = new DaySummary();
			d.geProfit = 1_234_567;
			d.lootValue = 98_765_432;
			d.xpGained = 123_456;
			d.steps = 4_321;
			d.playSeconds = 3 * 3600 + 25 * 60;
			holder[0].setStats(d, 987_654_321L);
			holder[0].setAccount("SomeVeryLongAccountName");
			holder[0].setStatus(status, false);
		});
		// the setters above queue their updates with invokeLater; wait for them to run
		SwingUtilities.invokeAndWait(() ->
		{
		});
		return holder[0];
	}

	private static void layout(RuneGitPanel panel, int height)
	{
		panel.setSize(SIDEBAR_WIDTH, height);
		// Two passes: the scroll pane decides on its scrollbar during the first.
		layoutTree(panel);
		layoutTree(panel);
	}

	private static void layoutTree(Component c)
	{
		if (c instanceof Container)
		{
			((Container) c).doLayout();
			for (Component child : ((Container) c).getComponents())
			{
				layoutTree(child);
			}
		}
	}

	private static void collect(Container c, Predicate<Component> match, List<Component> out)
	{
		for (Component child : c.getComponents())
		{
			if (match.test(child))
			{
				out.add(child);
			}
			if (child instanceof Container)
			{
				collect((Container) child, match, out);
			}
		}
	}

	private static Component one(Container root, Predicate<Component> match)
	{
		List<Component> found = new ArrayList<>();
		collect(root, match, found);
		assertEquals("expected exactly one match", 1, found.size());
		return found.get(0);
	}

	private static Component button(Container root, String text)
	{
		return one(root, c -> c instanceof JButton && text.equals(((JButton) c).getText()));
	}

	private static Component label(Container root, String text)
	{
		return one(root, c -> c instanceof JLabel && text.equals(((JLabel) c).getText()));
	}

	private static int yIn(Component c, Container root)
	{
		return SwingUtilities.convertPoint(c.getParent(), c.getX(), c.getY(), root).y;
	}

	private static int rightIn(Component c, Container root)
	{
		return SwingUtilities.convertPoint(c.getParent(), c.getX() + c.getWidth(), c.getY(), root).x;
	}

	private static void overflows(Container c, String indent, List<String> problems)
	{
		for (Component child : c.getComponents())
		{
			if (child.getX() < 0 || child.getX() + child.getWidth() > c.getWidth())
			{
				problems.add(indent + child.getClass().getSimpleName() + " x=" + child.getX() + " w=" + child.getWidth()
					+ " parentW=" + c.getWidth());
			}
			if (child instanceof Container)
			{
				overflows((Container) child, indent + "  ", problems);
			}
		}
	}

	@Test
	public void nothingOverflowsAndButtonsSpanTheFullWidth() throws Exception
	{
		// 900px tall: plenty of room. 250px tall: too short, so a scrollbar appears and narrows the viewport.
		for (int height : new int[]{900, 250})
		{
			RuneGitPanel panel = build(LONG_PATH, LONG_STATUS);
			List<String> problems = new ArrayList<>();
			SwingUtilities.invokeAndWait(() ->
			{
				layout(panel, height);
				overflows(panel, "", problems);
				int visible = SwingUtilities.getAncestorOfClass(JViewport.class, button(panel, "Sync now")).getWidth();
				for (String text : new String[]{"Sync now", "Test connection", "Re-upload everything"})
				{
					Component b = button(panel, text);
					if (b.getWidth() != b.getParent().getWidth())
					{
						problems.add(text + " is " + b.getWidth() + "px in a " + b.getParent().getWidth() + "px row");
					}
					if (b.getPreferredSize().width > b.getWidth())
					{
						problems.add(text + " wants " + b.getPreferredSize().width + " but has " + b.getWidth() + " (clipped)");
					}
					if (rightIn(b, panel) > visible)
					{
						problems.add(text + " ends at " + rightIn(b, panel) + " but only " + visible + "px are visible");
					}
				}
			});
			assertTrue("height " + height + " layout problems: " + problems, problems.isEmpty());
		}
	}

	@Test
	public void statsAreAtTheTopAndTheSyncBlockIsPinnedToTheBottom() throws Exception
	{
		RuneGitPanel panel = build(LONG_PATH, LONG_STATUS);
		int[] y = new int[5];
		int[] panelHeight = new int[1];
		SwingUtilities.invokeAndWait(() ->
		{
			layout(panel, 900);
			panelHeight[0] = panel.getHeight();
			y[0] = yIn(label(panel, "RuneGit"), panel);
			y[1] = yIn(label(panel, "GE profit today"), panel);
			y[2] = yIn(button(panel, "Sync now"), panel);
			Component path = one(panel, c -> c instanceof JLabel && LONG_PATH.equals(((JLabel) c).getToolTipText()));
			y[3] = yIn(path, panel) + path.getHeight();
			y[4] = yIn(label(panel, "Lifetime GE profit"), panel);
		});
		assertTrue("title at the top: " + y[0], y[0] < 20);
		assertTrue("stats near the top: " + y[1], y[1] < 100);
		assertTrue("last stat is above the sync block, with free space between", y[2] - y[4] > 300);
		assertTrue("sync button in the lower part of the panel: " + y[2], y[2] > 600);
		assertTrue("data path ends at the bottom edge (" + y[3] + " of " + panelHeight[0] + ")",
			y[3] >= panelHeight[0] - 12 && y[3] <= panelHeight[0]);
	}

	@Test
	public void aShortWindowScrollsInsteadOfClipping() throws Exception
	{
		RuneGitPanel panel = build(LONG_PATH, LONG_STATUS);
		boolean[] scrollbar = new boolean[1];
		int[] contentHeight = new int[2];
		SwingUtilities.invokeAndWait(() ->
		{
			layout(panel, 250);
			JScrollPane sp = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, button(panel, "Sync now"));
			scrollbar[0] = sp.getVerticalScrollBar().isVisible();
			Component content = sp.getViewport().getView();
			contentHeight[0] = content.getHeight();
			contentHeight[1] = content.getPreferredSize().height;
		});
		assertTrue("scrollbar should be shown when the panel is too short", scrollbar[0]);
		assertTrue("content keeps its full height so everything is reachable by scrolling",
			contentHeight[0] >= contentHeight[1] && contentHeight[1] > 250);
	}

	@Test
	public void longTextDoesNotChangeThePanelsPreferredWidth() throws Exception
	{
		RuneGitPanel shortText = build("C:\\a", "ok");
		RuneGitPanel longText = build(LONG_PATH, LONG_STATUS + " " + LONG_STATUS);
		int[] widths = new int[2];
		SwingUtilities.invokeAndWait(() ->
		{
			widths[0] = shortText.getPreferredSize().width;
			widths[1] = longText.getPreferredSize().width;
		});
		assertEquals(widths[0], widths[1]);
		assertEquals(SIDEBAR_WIDTH, widths[1]);
	}

	@Test
	public void wrapHtmlKeepsEveryLineWithinTheWidthAndLosesNothing()
	{
		Font font = FontManager.getRunescapeSmallFont();
		FontMetrics fm = new JLabel().getFontMetrics(font);
		int width = RuneGitPanel.CONTENT_WIDTH - 8;
		String[] inputs = {
			LONG_PATH,
			LONG_STATUS,
			"Sync failed: Access denied or rate limited (403): API rate limit exceeded for user ID 12345",
			"averyveryveryveryveryveryveryveryveryveryverylongsingletokenwithoutanybreakpoints",
			"a < b & c > d",
			""
		};
		for (String in : inputs)
		{
			String html = RuneGitPanel.wrapHtml(in, fm, width);
			String body = html.substring("<html>".length(), html.length() - "</html>".length());
			for (String line : body.split("<br>", -1))
			{
				String text = line.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
				assertTrue("line too wide (" + fm.stringWidth(text) + " > " + width + "): " + text, fm.stringWidth(text) <= width);
			}
			String rejoined = body.replace("<br>", "").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
			assertEquals("no characters may be lost or added", in, rejoined);
		}
		assertTrue("a long path should have been broken into several lines",
			RuneGitPanel.wrapHtml(LONG_PATH, fm, width).contains("<br>"));
		assertTrue("windows paths break after backslashes, not mid-word",
			RuneGitPanel.wrapHtml(LONG_PATH, fm, width).contains("\\<br>"));
	}

	@Test
	public void optionalPicture() throws Exception
	{
		String out = System.getenv("RUNEGIT_PANEL_PNG");
		if (out == null || out.isEmpty())
		{
			return;
		}
		RuneGitPanel panel = build(LONG_PATH, LONG_STATUS);
		BufferedImage[] img = new BufferedImage[1];
		SwingUtilities.invokeAndWait(() ->
		{
			layout(panel, 560);
			img[0] = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
			Graphics2D g = img[0].createGraphics();
			panel.paint(g);
			g.dispose();
		});
		ImageIO.write(img[0], "png", new File(out));
	}
}

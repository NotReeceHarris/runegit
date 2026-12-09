package com.runegit;

import com.runegit.data.Models.DaySummary;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.ScrollPaneConstants;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;

/**
 * Side panel. Today's numbers sit at the top; the sync status, buttons and data path are pinned to the bottom edge of
 * the sidebar. If the window is too short for both, the panel scrolls instead of clipping.
 * <p>
 * Each block stacks one row per component at the full panel width ({@link Rows}). Text that can
 * be long (status, data path) is wrapped to that width by hand instead of being allowed to push the layout wider.
 */
public class RuneGitPanel extends PluginPanel
{
	public interface Actions
	{
		void syncNow();

		void testConnection();

		void forceResync();
	}

	/** Width available to a row: the panel minus its border on both sides. */
	static final int CONTENT_WIDTH = PluginPanel.PANEL_WIDTH - 2 * PluginPanel.BORDER_OFFSET;
	/** HTML labels get a little less, so rounding in the HTML renderer never causes a horizontal overflow. */
	private static final int TEXT_WIDTH = CONTENT_WIDTH - 8;

	private final JLabel account = new JLabel("Not logged in");
	private final JLabel status = new JLabel();
	private final JLabel profit = valueLabel();
	private final JLabel flips = valueLabel();
	private final JLabel tax = valueLabel();
	private final JLabel kills = valueLabel();
	private final JLabel loot = valueLabel();
	private final JLabel xp = valueLabel();
	private final JLabel steps = valueLabel();
	private final JLabel played = valueLabel();
	private final JLabel lifetime = valueLabel();
	private final JButton syncButton = new JButton("Sync now");
	private final JButton testButton = new JButton("Test connection");
	private final JButton resyncButton = new JButton("Re-upload everything");

	public RuneGitPanel(Actions actions, String dataPath)
	{
		// wrap=false: no PluginPanel scroll pane (it would top-align everything), we do our own scrolling below.
		super(false);
		setLayout(new BorderLayout());
		setBackground(ColorScheme.DARK_GRAY_COLOR);

		JPanel top = rows();
		JLabel title = new JLabel("RuneGit");
		title.setFont(FontManager.getRunescapeBoldFont());
		title.setForeground(Color.WHITE);
		top.add(title);

		account.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		top.add(account);

		JPanel stats = new JPanel(new GridLayout(0, 2, 4, 4));
		stats.setOpaque(false);
		stats.setBorder(BorderFactory.createEmptyBorder(6, 0, 6, 0));
		addRow(stats, "GE profit today", profit);
		addRow(stats, "Flips", flips);
		addRow(stats, "GE tax (est.)", tax);
		addRow(stats, "Kills", kills);
		addRow(stats, "Loot value", loot);
		addRow(stats, "XP gained", xp);
		addRow(stats, "Steps", steps);
		addRow(stats, "Time played", played);
		addRow(stats, "Lifetime GE profit", lifetime);
		top.add(stats);

		JPanel bottom = rows();
		status.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		status.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
		bottom.add(status);

		syncButton.addActionListener(e -> actions.syncNow());
		testButton.addActionListener(e -> actions.testConnection());
		resyncButton.addActionListener(e -> actions.forceResync());
		resyncButton.setToolTipText("Forget what was pushed and upload every file again (use after wiping the repo).");
		bottom.add(syncButton);
		bottom.add(testButton);
		bottom.add(resyncButton);

		JLabel path = new JLabel();
		path.setFont(FontManager.getRunescapeSmallFont());
		path.setText(wrapHtml("Local data: " + dataPath, path.getFontMetrics(path.getFont()), TEXT_WIDTH));
		path.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		path.setToolTipText(dataPath);
		path.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
		bottom.add(path);

		FillPanel content = new FillPanel();
		content.setLayout(new BorderLayout());
		content.setBackground(ColorScheme.DARK_GRAY_COLOR);
		content.setBorder(BorderFactory.createEmptyBorder(BORDER_OFFSET, BORDER_OFFSET, BORDER_OFFSET, BORDER_OFFSET));
		content.add(top, BorderLayout.NORTH);
		content.add(bottom, BorderLayout.SOUTH);

		JScrollPane scroll = new JScrollPane(content);
		scroll.setBorder(null);
		scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
		scroll.getVerticalScrollBar().setUnitIncrement(16);
		add(scroll, BorderLayout.CENTER);

		setStatus("Starting...", false);
	}

	/** One full-width row per component, each at its own natural height. */
	private static JPanel rows()
	{
		return new Rows();
	}

	/**
	 * A vertical stack where {@code add(component)} appends a row that is exactly as wide as the container. (RuneLite's
	 * DynamicGridLayout rescales rows by a float factor and truncates, which leaves them 1px short.)
	 */
	static class Rows extends JPanel
	{
		private static final int GAP = 3;
		private int next;

		Rows()
		{
			super(new GridBagLayout());
			setOpaque(false);
		}

		@Override
		protected void addImpl(Component comp, Object constraints, int index)
		{
			if (constraints == null)
			{
				GridBagConstraints c = new GridBagConstraints();
				c.gridx = 0;
				c.gridy = next;
				c.weightx = 1;
				c.fill = GridBagConstraints.HORIZONTAL;
				c.anchor = GridBagConstraints.NORTHWEST;
				c.insets = new Insets(next == 0 ? 0 : GAP, 0, 0, 0);
				next++;
				constraints = c;
			}
			super.addImpl(comp, constraints, index);
		}
	}

	/**
	 * Scroll-pane content that follows the viewport width, and is stretched to the viewport height when the viewport is
	 * taller than the content (which is what pins the bottom block to the bottom edge). When the content is taller it
	 * keeps its natural height and the scroll pane scrolls.
	 */
	static class FillPanel extends JPanel implements Scrollable
	{
		@Override
		public Dimension getPreferredScrollableViewportSize()
		{
			return getPreferredSize();
		}

		@Override
		public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction)
		{
			return 16;
		}

		@Override
		public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction)
		{
			return Math.max(16, visibleRect.height - 16);
		}

		@Override
		public boolean getScrollableTracksViewportWidth()
		{
			return true;
		}

		@Override
		public boolean getScrollableTracksViewportHeight()
		{
			return getParent() instanceof JViewport && getParent().getHeight() > getPreferredSize().height;
		}
	}

	private static JLabel valueLabel()
	{
		JLabel l = new JLabel("-");
		l.setForeground(Color.WHITE);
		l.setHorizontalAlignment(JLabel.RIGHT);
		return l;
	}

	private static void addRow(JPanel p, String name, JLabel value)
	{
		JLabel n = new JLabel(name);
		n.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		p.add(n);
		p.add(value);
	}

	private static String escape(String s)
	{
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	/**
	 * Word-wraps {@code text} to {@code width} pixels using the real font metrics and returns it as HTML with explicit
	 * line breaks. Swing's own HTML wrapping only breaks at spaces, so a long token like a repo path or a file path would
	 * be clipped or force the panel wider; here lines also break after {@code / \ @ -}, and a token that is still too
	 * wide is split mid-way. Every line is therefore guaranteed to fit.
	 */
	static String wrapHtml(String text, FontMetrics fm, int width)
	{
		StringBuilder html = new StringBuilder("<html>");
		StringBuilder line = new StringBuilder();
		for (String token : text.split("(?<=[ /\\\\@-])"))
		{
			if (line.length() > 0 && fm.stringWidth(line + token) > width)
			{
				html.append(escape(line.toString())).append("<br>");
				line.setLength(0);
			}
			line.append(token);
			while (fm.stringWidth(line.toString()) > width && line.length() > 1)
			{
				int cut = line.length() - 1;
				while (cut > 1 && fm.stringWidth(line.substring(0, cut)) > width)
				{
					cut--;
				}
				html.append(escape(line.substring(0, cut))).append("<br>");
				line.delete(0, cut);
			}
		}
		return html.append(escape(line.toString())).append("</html>").toString();
	}

	public void setAccount(String name)
	{
		SwingUtilities.invokeLater(() -> account.setText(name == null ? "Not logged in" : name));
	}

	public void setStatus(String message, boolean error)
	{
		SwingUtilities.invokeLater(() ->
		{
			status.setForeground(error ? ColorScheme.PROGRESS_ERROR_COLOR : ColorScheme.LIGHT_GRAY_COLOR);
			status.setText(wrapHtml(message, status.getFontMetrics(status.getFont()), TEXT_WIDTH));
		});
	}

	public void setBusy(boolean busy)
	{
		SwingUtilities.invokeLater(() ->
		{
			syncButton.setEnabled(!busy);
			testButton.setEnabled(!busy);
			resyncButton.setEnabled(!busy);
		});
	}

	public void setStats(DaySummary d, long lifetimeProfit)
	{
		SwingUtilities.invokeLater(() ->
		{
			profit.setText(gp(d.geProfit));
			profit.setForeground(d.geProfit < 0 ? ColorScheme.PROGRESS_ERROR_COLOR
				: d.geProfit > 0 ? ColorScheme.PROGRESS_COMPLETE_COLOR : Color.WHITE);
			flips.setText(Integer.toString(d.flips));
			tax.setText(gp(d.geTax));
			kills.setText(Integer.toString(d.kills));
			loot.setText(gp(d.lootValue));
			xp.setText(String.format("%,d", d.xpGained));
			steps.setText(String.format("%,d", d.steps));
			long mins = Math.round(d.playSeconds / 60.0);
			played.setText(mins / 60 + "h " + mins % 60 + "m");
			lifetime.setText(gp(lifetimeProfit));
		});
	}

	private static String gp(long v)
	{
		return String.format("%,d gp", v);
	}

	static BufferedImage icon()
	{
		BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
		java.awt.Graphics2D g = img.createGraphics();
		g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
		g.setColor(new Color(0xF0, 0x50, 0x32));
		g.setStroke(new java.awt.BasicStroke(2f));
		g.drawLine(4, 3, 4, 13);
		g.drawLine(4, 9, 11, 5);
		g.fillOval(1, 0, 6, 6);
		g.fillOval(1, 10, 6, 6);
		g.fillOval(9, 2, 6, 6);
		g.dispose();
		return img;
	}
}
